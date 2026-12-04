package com.processing.api.support;

import io.restassured.builder.RequestSpecBuilder;
import io.restassured.http.ContentType;
import io.restassured.specification.RequestSpecification;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.AfterEach;

import java.time.Duration;
import java.util.Map;

import static io.restassured.RestAssured.given;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.*;

/** HTTP only: no JDBC, AMQP clients, Spring context or shared mutable REST-assured globals. */
public abstract class ApiTest {
    public static final Duration DELIVERY_TIMEOUT = Duration.ofSeconds(10);
    public static final Duration POLL_INTERVAL = Duration.ofMillis(200);
    public static final Duration ABSENCE_WINDOW = Duration.ofSeconds(3);

    public static RequestSpecification spec(String service, int port) {
        return new RequestSpecBuilder()
                .setBaseUri(System.getProperty("api." + service + ".url", "http://localhost:" + port))
                .setContentType(ContentType.JSON)
                .setAccept(ContentType.JSON)
                .setConfig(io.restassured.config.RestAssuredConfig.config()
                        .logConfig(io.restassured.config.LogConfig.logConfig().enableLoggingOfRequestAndResponseIfValidationFails())
                        .httpClient(
                        io.restassured.config.HttpClientConfig.httpClientConfig()
                                .setParam("http.connection.timeout", 5000)
                                .setParam("http.socket.timeout", 30000)))
                .build();
    }

    protected static final RequestSpecification GATEWAY = spec("gateway", 8080);
    protected static final RequestSpecification CARDS = spec("cards", 8081);
    protected static final RequestSpecification SWITCH = spec("switch", 8082);
    protected static final RequestSpecification AUTH = spec("auth", 8083);
    protected static final RequestSpecification LOGGER = spec("logger", 8088);
    protected static final RequestSpecification MERCHANT = spec("merchant", 8084);
    protected static final RequestSpecification BIN = spec("bin", 8096);

    @AfterEach
    void restoreGatewayReadRoutes() {
        // Negative contracts may expose real downstream 500s and open Gateway circuits.
        // Recover through safe, valid HTTP probes, including after an assertion failure.
        // Never retry the test request or replace its original failed assertion.
        await().alias("Gateway card route recovers after negative contract")
                .atMost(Duration.ofSeconds(30)).pollInterval(Duration.ofSeconds(1))
                .untilAsserted(() -> given().spec(GATEWAY).queryParam("limit", 1)
                        .get("/api/cards").then().statusCode(200)
                        .body("cards", notNullValue(), "total", greaterThanOrEqualTo(0)));
        await().alias("Gateway logger route recovers after negative contract")
                .atMost(Duration.ofSeconds(30)).pollInterval(Duration.ofSeconds(1))
                .untilAsserted(() -> given().spec(GATEWAY).queryParam("limit", 1)
                        .get("/api/transactions/search").then().statusCode(200)
                        .body("transactions", notNullValue(), "total", greaterThanOrEqualTo(0)));
    }

    @BeforeAll
    static void requireStack() {
        await().alias("Gateway and authorizing/logging services ready")
                .atMost(Duration.ofSeconds(120)).pollInterval(Duration.ofSeconds(1))
                .ignoreExceptionsMatching(error -> error instanceof java.io.IOException)
                .untilAsserted(() -> {
                    given().spec(GATEWAY).when().get("/health").then().statusCode(200)
                            .body("service", equalTo("gateway"), "status", equalTo("ok"));
                    for (var service : new RequestSpecification[]{CARDS, SWITCH, AUTH, LOGGER, MERCHANT}) {
                        given().spec(service).when().get("/health").then().statusCode(200)
                                .body("status", equalTo("ok"));
                    }
                    given().spec(BIN).when().get("/actuator/health").then().statusCode(200)
                            .body("status", equalTo("UP"));
                });
    }

    protected static Map<String, Object> createCard() {
        return createCard(10000, 20000, 50000);
    }

    protected static Map<String, Object> createCard(int daily, int monthly, int balance) {
        return given().spec(GATEWAY).body(Data.card(daily, monthly, balance))
                .when().post("/api/cards").then().statusCode(201)
                .body("id", matchesPattern(Data.UUID_PATTERN), "pan", matchesPattern("400000\\d{10}"),
                        "status", equalTo("ACTIVE"), "currencyCode", equalTo("643"),
                        "dailyLimit", equalTo(daily), "monthlyLimit", equalTo(monthly),
                        "availableBalance", equalTo(balance))
                .extract().jsonPath().getMap("$");
    }

    protected static void patch(String pan, Map<String, Object> body) {
        given().spec(GATEWAY).body(body).when().patch("/api/cards/{pan}", pan)
                .then().statusCode(200).body("pan", equalTo(pan));
    }

    protected static void balance(String pan, int expected) {
        // Direct HTTP avoids Gateway cache while observing a downstream reservation.
        given().spec(CARDS).when().get("/api/cards/{pan}", pan).then().statusCode(200)
                .body("pan", equalTo(pan), "availableBalance", equalTo(expected));
    }

    protected static void store(Map<String, Object> tx) {
        given().spec(LOGGER).body(tx).when().post("/api/internal/log").then().statusCode(201)
                .body("id", equalTo(tx.get("id")), "status", equalTo("stored"));
    }

    protected static void noTransactions(String pan) {
        given().spec(GATEWAY).queryParam("pan", pan).when().get("/api/transactions/search")
                .then().statusCode(200).body("total", equalTo(0), "transactions", hasSize(0));
    }
}
