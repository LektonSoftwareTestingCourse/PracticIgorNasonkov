package com.processing.api;

import com.processing.api.support.ApiTest;
import com.processing.api.support.Data;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Map;

import static io.restassured.RestAssured.given;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.*;

class LoggerApiTest extends ApiTest {
    @Test
    void identicalRedeliveryReturnsExistingRecordAndExactlyOneSearchRow() {
        // given — InternalTransactionController: 201 new, 200 identical duplicate
        var body = Data.transaction();
        store(body);
        // when
        var response = given().spec(LOGGER).body(body).when().post("/api/internal/log");
        // then
        org.junit.jupiter.api.Assertions.assertAll("redelivery response and observable storage effect",
                () -> response.then().statusCode(200).body("id", equalTo(body.get("id")), "pan", equalTo(body.get("pan")),
                        "stan", equalTo(body.get("stan")), "status", equalTo("APPROVED"), "amount", equalTo(100)),
                () -> await().during(ABSENCE_WINDOW).atMost(DELIVERY_TIMEOUT).pollInterval(POLL_INTERVAL).untilAsserted(() ->
                        given().spec(GATEWAY).queryParam("pan", body.get("pan")).when().get("/api/transactions/search")
                                .then().statusCode(200).body("total", equalTo(1), "transactions", hasSize(1),
                                        "transactions[0].id", equalTo(body.get("id")), "transactions[0].amount", equalTo(100))));
    }

    @Test
    void createdAtMetadataDoesNotMakeRedeliveryConflict() {
        // given — TransactionMapper.matches explicitly excludes createdAt metadata
        var body = Data.transaction();
        store(body);
        body.put("createdAt", java.time.Instant.now().plusSeconds(1).toString());
        // when
        var response = given().spec(LOGGER).body(body).when().post("/api/internal/log");
        // then
        response.then().statusCode(200).body("id", equalTo(body.get("id")), "status", equalTo("APPROVED"),
                "amount", equalTo(100), "pan", equalTo(body.get("pan")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"mti", "amount", "stan", "merchantId", "status", "pan", "rrn", "processingCode",
            "currencyCode", "terminalId", "terminalType", "mcc", "acquirerId", "issuerId", "acquiringFee",
            "declineReason", "authCode", "processingTimeMs", "transmissionDateTime"})
    void conflictingRedeliveryPreservesOriginal(String field) {
        // given — TransactionMapper.matches compares data, not only UUID
        var body = Data.transaction();
        store(body);
        var original = new java.util.LinkedHashMap<>(body);
        body.put(field, switch (field) {
            case "amount" -> 101;
            case "status" -> "DECLINED";
            case "pan" -> Data.missingPan();
            case "stan" -> body.get("stan").equals("999999") ? "888888" : "999999";
            case "merchantId" -> "M99999999999999";
            case "mti" -> "0400";
            case "rrn" -> body.get("rrn").equals("999999999999") ? "888888888888" : "999999999999";
            case "processingCode" -> "200000";
            case "currencyCode" -> "840";
            case "terminalId" -> "APIOTHER";
            case "terminalType" -> "ATM";
            case "mcc" -> "5812";
            case "acquirerId" -> "ACQ002";
            case "issuerId" -> "ISS002";
            case "acquiringFee", "processingTimeMs" -> 2;
            case "declineReason" -> "CARD_BLOCKED";
            case "authCode" -> "XYZ987";
            case "transmissionDateTime" -> java.time.Instant.parse((String) body.get(field)).plusSeconds(1).toString();
            default -> throw new IllegalArgumentException(field);
        });
        // when
        var response = given().spec(LOGGER).body(body).when().post("/api/internal/log");
        // then
        response.then().statusCode(409).body("error", equalTo("Transaction conflict"),
                "serviceName", equalTo("transaction-logger"), "message", containsString((String) body.get("id")),
                "retryAfterMs", equalTo("0"));
        given().spec(GATEWAY).queryParam("pan", original.get("pan")).when().get("/api/transactions/search")
                .then().statusCode(200).body("total", equalTo(1), "transactions", hasSize(1),
                        "transactions[0].amount", equalTo(100), "transactions[0].stan", equalTo(original.get("stan")),
                        "transactions[0].status", equalTo("APPROVED"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"id", "mti", "stan", "pan", "processingCode", "amount", "currencyCode",
            "terminalId", "merchantId", "mcc", "acquirerId", "status", "transmissionDateTime", "createdAt"})
    void requiredLogFieldIdentifiesFieldAndRule(String field) {
        // given — TransactionRequest Jakarta validation; one missing field per request
        var body = Data.transaction();
        body.remove(field);
        // when
        var response = given().spec(LOGGER).body(body).when().post("/api/internal/log");
        // then
        response.then().statusCode(400).body("serviceName", equalTo("transaction-logger"),
                "error", equalTo("Validation error"), "message", containsString(field + ":"),
                "retryAfterMs", equalTo("0"));
        if (!field.equals("pan")) {
            noTransactions((String) body.get("pan"));
        }
    }

    @ParameterizedTest
    @CsvSource({"mti,12345", "stan,12345", "stan,1234567", "stan,ABCDEF", "pan,123456789012345",
            "processingCode,12345", "processingCode,1234567", "processingCode,ABCDEF",
            "currencyCode,64", "currencyCode,6430", "currencyCode,ABC", "mcc,541", "mcc,54111", "mcc,ABCD",
            "terminalId,123456789", "merchantId,1234567890123456", "acquirerId,12345678901",
            "issuerId,12345678901", "rrn,1234567890123", "authCode,1234567", "terminalType,12345678901"})
    void invalidLogStringIdentifiesField(String field, String value) {
        // given — TransactionRequest lengths/patterns (different from AuthorizationRequest)
        var body = Data.transaction();
        body.put(field, value);
        // when
        var response = given().spec(LOGGER).body(body).when().post("/api/internal/log");
        // then
        response.then().statusCode(400).body("serviceName", equalTo("transaction-logger"),
                "error", equalTo("Validation error"), "message", containsString(field + ":"));
    }

    @Test
    void declineReasonLengthBoundary() {
        // given — TransactionRequest @Size(max=100), one above the limit
        var body = Data.transaction();
        body.put("declineReason", "X".repeat(101));
        // when
        var response = given().spec(LOGGER).body(body).when().post("/api/internal/log");
        // then
        response.then().statusCode(400).body("serviceName", equalTo("transaction-logger"),
                "error", equalTo("Validation error"), "message", containsString("declineReason:"));
        body.put("declineReason", "X".repeat(100));
        store(body);
    }

    @ParameterizedTest
    @ValueSource(strings = {"id", "status", "createdAt", "transmissionDateTime"})
    void unsupportedTypedValue(String field) {
        // given — UUID, enum and Instant conversions fail before Jakarta validation
        var body = Data.transaction();
        body.put(field, "unsupported");
        // when
        var response = given().spec(LOGGER).body(body).when().post("/api/internal/log");
        // then
        response.then().statusCode(400).body("serviceName", equalTo("transaction-logger"),
                "error", equalTo("Invalid request body"),
                "message", equalTo("Request body is malformed or contains unsupported values"));
    }

    @ParameterizedTest
    @CsvSource({"amount,0", "amount,-1", "acquiringFee,-1", "processingTimeMs,-1"})
    void invalidLogNumber(String field, int value) {
        // given — positive amount and nonnegative optional fee/time
        var body = Data.transaction();
        body.put(field, value);
        // when
        var response = given().spec(LOGGER).body(body).when().post("/api/internal/log");
        // then
        response.then().statusCode(400).body("serviceName", equalTo("transaction-logger"),
                "error", equalTo("Validation error"), "message", containsString(field + ":"));
    }

    @Test
    void malformedLogBody() {
        // given — Logger GlobalExceptionHandler.handleMalformedJson
        var request = given().spec(LOGGER).body("{");
        // when
        var response = request.when().post("/api/internal/log");
        // then
        response.then().statusCode(400).body("serviceName", equalTo("transaction-logger"),
                "error", equalTo("Invalid request body"), "retryAfterMs", equalTo("0"),
                "message", equalTo("Request body is malformed or contains unsupported values"));
    }
}
