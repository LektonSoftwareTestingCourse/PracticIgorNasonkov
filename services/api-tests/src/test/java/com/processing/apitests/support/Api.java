package com.processing.apitests.support;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.restassured.builder.RequestSpecBuilder;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;

import java.time.Duration;
import java.util.Map;

import static io.restassured.RestAssured.given;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.*;

/** Only HTTP is used, including fixture preparation and observation of side effects. */
public final class Api {
    public static final Duration DELIVERY_TIMEOUT = Duration.ofSeconds(10);
    public static final Duration POLL = Duration.ofMillis(200);
    public static final Duration QUIET_WINDOW = Duration.ofSeconds(3);
    public static final RequestSpecification GATEWAY = spec("gateway", 8080);
    public static final RequestSpecification CARDS = spec("cards", 8081);
    public static final RequestSpecification SWITCH = spec("switch", 8082);
    public static final RequestSpecification AUTH = spec("auth", 8083);
    public static final RequestSpecification MERCHANT = spec("merchant", 8084);
    public static final RequestSpecification LOGGER = spec("logger", 8088);
    public static final RequestSpecification BIN = spec("bin", 8096);

    private Api() { }

    private static RequestSpecification spec(String service, int port) {
        return new RequestSpecBuilder()
                .setBaseUri(System.getProperty("api." + service + ".url", "http://localhost:" + port))
                .setContentType(ContentType.JSON).setAccept(ContentType.JSON)
                .setConfig(io.restassured.config.RestAssuredConfig.config().httpClient(
                        io.restassured.config.HttpClientConfig.httpClientConfig()
                                .setParam("http.connection.timeout", 5000)
                                .setParam("http.socket.timeout", 15000)))
                .build();
    }

    public static Response post(RequestSpecification target, String path, ObjectNode body) {
        return given().spec(target).body(body.toString()).when().post(path);
    }

    public static ObjectNode card(int balance, int daily, int monthly) {
        ObjectNode request = Data.card(balance, daily, monthly);
        return Data.JSON.valueToTree(post(GATEWAY, "/api/cards", request).then().statusCode(201)
                .body("pan", matchesPattern("[0-9]{16}"))
                .body("status", equalTo("ACTIVE"))
                .body("availableBalance", equalTo(balance))
                .body("dailyLimit", equalTo(daily)).body("monthlyLimit", equalTo(monthly))
                .extract().as(Map.class));
    }

    public static String freshPan() {
        return card(10000, 10000, 100000).path("pan").asText();
    }

    public static void patch(String pan, ObjectNode body) {
        given().spec(GATEWAY).body(body.toString()).when().patch("/api/cards/{pan}", pan)
                .then().statusCode(200).body("pan", equalTo(pan));
    }

    public static Response search(String pan) {
        return given().spec(GATEWAY).queryParam("pan", pan).when().get("/api/transactions/search");
    }

    public static void stored(ObjectNode transaction) {
        post(LOGGER, "/api/internal/log", transaction).then().statusCode(201)
                .body("id", equalTo(transaction.path("id").asText())).body("status", equalTo("stored"));
    }

    public static void balance(String pan, int expected) {
        // Direct CMS read avoids Gateway's five-minute card cache hiding a debit/rollback.
        given().spec(CARDS).when().get("/api/cards/{pan}", pan).then().statusCode(200)
                .body("pan", equalTo(pan)).body("availableBalance", equalTo(expected));
    }

    public static void eventuallyStored(String pan, String stan) {
        await().alias("Gateway transaction reaches searchable HTTP storage")
                .atMost(DELIVERY_TIMEOUT).pollInterval(POLL).untilAsserted(() ->
                        search(pan).then().statusCode(200)
                                .body("transactions.findAll { it.stan == '" + stan + "' }", hasSize(1))
                                .body("transactions.find { it.stan == '" + stan + "' }.pan", equalTo(pan)));
    }

    public static void noTransactionDuringWindow(String pan) {
        // untilAsserted alone would succeed on the first empty result: during is essential.
        await().alias("no late transaction appears after rejection/rollback")
                .during(QUIET_WINDOW).atMost(QUIET_WINDOW.plusSeconds(2)).pollInterval(POLL)
                .untilAsserted(() -> search(pan).then().statusCode(200)
                        .body("total", equalTo(0)).body("transactions", hasSize(0)));
    }
}
