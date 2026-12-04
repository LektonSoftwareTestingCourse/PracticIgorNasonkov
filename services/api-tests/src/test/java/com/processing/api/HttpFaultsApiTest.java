package com.processing.api;

import com.processing.api.support.ApiTest;
import com.processing.api.support.Data;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import static io.restassured.RestAssured.given;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.*;

/** Separate real Authorization/Gateway instances, only their HTTP dependencies are replaced. */
class HttpFaultsApiTest extends ApiTest {
    private static final io.restassured.specification.RequestSpecification CONTROL = spec("fault-control", 28099);
    private static final io.restassured.specification.RequestSpecification FAULT_AUTH = spec("fault-auth", 28083);
    private static final io.restassured.specification.RequestSpecification FAULT_GATEWAY = spec("fault-gateway", 28080);
    private static final io.restassured.specification.RequestSpecification FAULT_MERCHANT = spec("fault-merchant", 28084);

    @ParameterizedTest
    @CsvSource({"503,502", "500,502", "404,502"})
    void merchantCardDependencyFailureIs502(int downstream, int status) {
        // given — real Merchant simulator calls its HTTP Gateway client to obtain cards
        rule("/api/cards", downstream, Map.of("error", "injected dependency failure", "serviceName", "card-management",
                "message", "injected card dependency unavailable", "retryAfterMs", "1000"));
        // when
        var response = given().spec(FAULT_MERCHANT).body(Map.of("count", 1, "tps", 1, "scenario", "grocery"))
                .when().post("/api/simulator/merchant/run");
        // then
        response.then().statusCode(status).body("serviceName", equalTo("card-management"),
                "message", equalTo("injected card dependency unavailable"), "error", equalTo("External service error"),
                "retryAfterMs", equalTo("1000"));
    }

    @Test
    void merchantEmptyCardPoolIs404() {
        // given — no changes to real cards; empty list is supplied only to isolated simulator
        rule("/api/cards", 200, Map.of("total", 0, "cards", java.util.List.of()));
        // when
        var response = given().spec(FAULT_MERCHANT).body(Map.of("count", 1, "tps", 1, "scenario", "grocery"))
                .when().post("/api/simulator/merchant/run");
        // then
        response.then().statusCode(404).body("serviceName", equalTo("Merchant acquirer simulator"), "message", containsString("Cards not found"));
    }

    private void rule(String path, int status, Object body) {
        var rule = new LinkedHashMap<String, Object>();
        rule.put("path", path);
        rule.put("status", status);
        rule.put("body", body);
        given().spec(CONTROL).body(rule).post("/__rules").then().statusCode(201).body("configured", equalTo(path));
    }

    private String card() {
        var pan = (String) createCard().get("pan");
        var model = given().spec(CARDS).get("/api/cards/{pan}", pan).then().statusCode(200)
                .extract().jsonPath().getMap("$");
        rule("/api/cards/" + pan, 200, model);
        return pan;
    }

    @ParameterizedTest
    @CsvSource({"400,404,14,CARD_NOT_FOUND", "404,404,14,CARD_NOT_FOUND", "402,403,05,CARD_BLOCKED",
            "500,503,96,SERVICE_UNAVAILABLE", "503,503,96,SERVICE_UNAVAILABLE", "418,503,96,SERVICE_UNAVAILABLE"})
    void getCardHttpFailureHasDomainReason(int downstream, int status, String code, String reason) {
        // given — CardManagementClientImpl.getCard status mapping / AuthServiceImpl
        var pan = Data.missingPan();
        rule("/api/cards/" + pan, downstream, Map.of("error", "injected CMS failure"));
        var body = Data.authorization(pan);
        // when
        var response = given().spec(FAULT_AUTH).body(body).when().post("/api/internal/authorize");
        // then
        response.then().statusCode(status).body("status", equalTo("DECLINED"), "responseCode", equalTo(code),
                "declineReason", equalTo(reason), "stan", equalTo(body.get("stan")), "authCode", nullValue(), "rrn", nullValue());
    }

    @Test
    void malformedCardResponseIsUnknownReasonNotApproval() {
        // given — invalid downstream enum cannot be decoded; AuthServiceImpl catches unexpected exception
        var pan = Data.missingPan();
        rule("/api/cards/" + pan, 200, Map.of("status", "UNSUPPORTED"));
        // when
        var response = given().spec(FAULT_AUTH).body(Data.authorization(pan)).when().post("/api/internal/authorize");
        // then
        response.then().statusCode(400).body("status", equalTo("DECLINED"), "responseCode", equalTo("05"),
                "declineReason", equalTo("UNKNOWN_REASON"), "authCode", nullValue());
    }

    @ParameterizedTest
    @CsvSource({"400,404,14,CARD_NOT_FOUND", "404,404,14,CARD_NOT_FOUND", "402,422,51,INSUFFICIENT_FUNDS",
            "500,503,96,SERVICE_UNAVAILABLE", "503,503,96,SERVICE_UNAVAILABLE", "409,503,96,RESERVATION_FAILED"})
    void reserveFailureHasDistinctReason(int downstream, int status, String code, String reason) {
        // given — reserve path is reached with ACTIVE card and enough balance/limits
        var pan = card();
        rule("/api/cards/" + pan + "/reserve", downstream, Map.of("error", "injected reserve failure"));
        // when
        var response = given().spec(FAULT_AUTH).body(Data.authorization(pan)).when().post("/api/internal/authorize");
        // then
        response.then().statusCode(status).body("status", equalTo("DECLINED"), "responseCode", equalTo(code), "declineReason", equalTo(reason));
        balance(pan, 50000);
        noTransactions(pan);
    }

    @Test
    void gatewayRateLimitHasRetryHeaderAndRecovers() {
        // given — isolated Gateway capacity=1, refill=1/s; malformed requests still consume tokens
        // Drain/refill is awaited by condition, never Thread.sleep.
        await().atMost(Duration.ofSeconds(5)).pollInterval(POLL_INTERVAL).untilAsserted(() ->
                given().spec(FAULT_GATEWAY).body("{").post("/api/transactions").then().statusCode(400)
                        .body("serviceName", equalTo("gateway")));
        // when
        var response = given().spec(FAULT_GATEWAY).body("{").when().post("/api/transactions");
        // then
        response.then().statusCode(429).header("Retry-After", equalTo("1"))
                .body("error", equalTo("RATE_LIMIT_EXCEEDED"), "message", equalTo("Too many requests. Try again later."),
                        "retryAfterMs", equalTo(1000));
        await().atMost(Duration.ofSeconds(5)).pollInterval(POLL_INTERVAL).untilAsserted(() ->
                given().spec(FAULT_GATEWAY).body("{").post("/api/transactions").then().statusCode(400)
                        .body("error", equalTo("VALIDATION_ERROR")));
    }

    @Test
    void gatewayCircuitOpensAfterFailuresAndRecovers() {
        // given — logger route shares circuit state; unique query avoids any response cache
        var path = "/api/dashboard/stats";
        rule(path, 503, Map.of("error", "injected logger unavailable"));
        // when — reach open state without depending on previous test state
        await().atMost(Duration.ofSeconds(5)).pollInterval(POLL_INTERVAL).untilAsserted(() ->
                given().spec(FAULT_GATEWAY).queryParam("test", UUID.randomUUID()).get(path).then().statusCode(503)
                        .header("Retry-After", equalTo("2"))
                        .body("error", equalTo("SERVICE_UNAVAILABLE"), "serviceName", equalTo("logger")));
        rule(path, 200, Map.of("totalTransactions", 0));
        // then — half-open probe succeeds and closes circuit
        await().atMost(Duration.ofSeconds(8)).pollInterval(POLL_INTERVAL).untilAsserted(() ->
                given().spec(FAULT_GATEWAY).get(path).then().statusCode(200).body("totalTransactions", equalTo(0)));
    }

    @Test
    void brokenHttpConnectionBecomesGateway503() {
        // given — real Gateway connects to a fixture which closes TCP without HTTP response
        var path = "/api/cards/" + Data.missingPan();
        given().spec(CONTROL).body(Map.of("path", path, "disconnect", true)).post("/__rules")
                .then().statusCode(201).body("configured", equalTo(path));
        // when
        var response = given().spec(FAULT_GATEWAY).when().get(path);
        // then
        response.then().statusCode(503).body("error", equalTo("SERVICE_UNAVAILABLE"), "serviceName", equalTo("cardManagement"),
                "message", containsString("temporarily unavailable"));
    }

    @Test
    void gatewayHealthReflectsUnavailableDependency() {
        // given — only isolated Gateway dependencies see this synthetic unhealthy response
        rule("/health", 503, Map.of("status", "down"));
        try {
            // when
            var response = given().spec(FAULT_GATEWAY).when().get("/health");
            // then — HealthService must propagate degraded dependency state
            response.then().statusCode(503).body("service", equalTo("gateway"), "status", equalTo("degraded"),
                    "version", not(isEmptyOrNullString()), "services.switch", equalTo("unavailable"),
                    "services.cardManagement", equalTo("unavailable"), "services.logger", equalTo("unavailable"));
        } finally {
            rule("/health", 200, Map.of("status", "ok"));
        }
    }

}
