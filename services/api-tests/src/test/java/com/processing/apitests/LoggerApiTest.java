package com.processing.apitests;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.processing.apitests.support.Api;
import com.processing.apitests.support.Checks;
import com.processing.apitests.support.Data;
import io.restassured.response.Response;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static com.processing.apitests.support.Api.*;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.*;

/** InternalTransactionController, TransactionRequest and TransactionService.store. */
class LoggerApiTest {
    @Test
    void newMessageReturnsStoredIdAndIsSearchable() {
        // given
        ObjectNode tx = Data.transaction();
        // when
        Response response = Api.post(LOGGER, "/api/internal/log", tx);
        // then
        response.then().statusCode(201).body("id", equalTo(tx.path("id").asText())).body("status", equalTo("stored"));
        search(tx.path("pan").asText()).then().statusCode(200).body("total", equalTo(1))
                .body("transactions", hasSize(1)).body("transactions[0].id", equalTo(tx.path("id").asText()))
                .body("transactions[0].amount", equalTo(100)).body("transactions[0].status", equalTo("APPROVED"));
    }

    @Test
    void identicalRedeliveryReturnsExistingAndDoesNotDuplicate() {
        // given
        ObjectNode tx = Data.transaction();
        stored(tx);
        // when
        Response response = Api.post(LOGGER, "/api/internal/log", tx);
        Response third = Api.post(LOGGER, "/api/internal/log", tx);
        // then — both response status and stable cardinality detect disabled deduplication.
        response.then().statusCode(200).body("id", equalTo(tx.path("id").asText()))
                .body("status", equalTo("APPROVED")).body("amount", equalTo(100));
        third.then().statusCode(200).body("id", equalTo(tx.path("id").asText())).body("stan", equalTo(tx.path("stan").asText()));
        search(tx.path("pan").asText()).then().statusCode(200).body("total", equalTo(1)).body("transactions", hasSize(1));
    }

    @ParameterizedTest
    @ValueSource(strings = {"amount", "pan", "stan", "merchantId", "status", "declineReason", "rrn"})
    void sameIdWithDifferentDataConflictsAndDoesNotOverwrite(String field) {
        // given
        ObjectNode tx = Data.transaction();
        stored(tx);
        ObjectNode changed = tx.deepCopy();
        switch (field) {
            case "amount" -> changed.put(field, 101);
            case "pan" -> changed.put(field, Data.unknownPan());
            case "stan" -> changed.put(field, tx.path(field).asText().equals("000000") ? "000001" : "000000");
            case "status" -> changed.put(field, "DECLINED");
            case "rrn" -> changed.put(field, "0".repeat(12));
            default -> changed.put(field, "different");
        }
        // when
        Response response = Api.post(LOGGER, "/api/internal/log", changed);
        // then
        Checks.error(response, 409, "transaction-logger").body("error", equalTo("Transaction conflict"))
                .body("message", containsString(tx.path("id").asText())).body("retryAfterMs", equalTo("0"));
        search(tx.path("pan").asText()).then().statusCode(200).body("total", equalTo(1))
                .body("transactions[0].id", equalTo(tx.path("id").asText())).body("transactions[0].amount", equalTo(100))
                .body("transactions[0].status", equalTo("APPROVED"));
    }

    @Test
    void redeliveryWithDifferentCreatedAtKeepsOriginalRecord() {
        // given — createdAt is explicitly excluded by TransactionMapper.matches.
        ObjectNode tx = Data.transaction();
        stored(tx);
        ObjectNode changed = tx.deepCopy().put("createdAt", "2020-01-01T00:00:00Z");
        // when
        Response response = Api.post(LOGGER, "/api/internal/log", changed);
        // then
        response.then().statusCode(200).body("id", equalTo(tx.path("id").asText()))
                .body("status", equalTo("APPROVED")).body("amount", equalTo(100));
        Response found = search(tx.path("pan").asText());
        found.then().statusCode(200).body("total", equalTo(1)).body("transactions", hasSize(1))
                .body("transactions[0].id", equalTo(tx.path("id").asText()));
        org.junit.jupiter.api.Assertions.assertEquals(java.time.Instant.parse(tx.path("createdAt").asText()),
                java.time.Instant.parse(found.jsonPath().getString("transactions[0].createdAt")));
    }

    @Test
    void differentIdsAreNotIncorrectlyDeduplicated() {
        // given
        ObjectNode first = Data.transaction();
        stored(first);
        ObjectNode second = first.deepCopy().put("id", java.util.UUID.randomUUID().toString());
        // when
        Response response = Api.post(LOGGER, "/api/internal/log", second);
        // then
        response.then().statusCode(201).body("id", equalTo(second.path("id").asText())).body("status", equalTo("stored"));
        search(first.path("pan").asText()).then().statusCode(200).body("total", equalTo(2)).body("transactions", hasSize(2));
    }

    record Invalid(String field, Object value, String rule) { }
    static Stream<Invalid> violations() {
        List<Invalid> result = new ArrayList<>();
        for (String field : List.of("id", "mti", "stan", "pan", "processingCode", "amount", "currencyCode",
                "terminalId", "merchantId", "mcc", "acquirerId", "status", "transmissionDateTime", "createdAt")) {
            result.add(new Invalid(field, null, "must not be null"));
        }
        for (String field : List.of("mti", "stan", "pan", "processingCode", "currencyCode", "terminalId",
                "merchantId", "mcc", "acquirerId")) {
            result.add(new Invalid(field, "", "blank"));
            result.add(new Invalid(field, " ", "blank"));
        }
        Map.of("mti", 4, "rrn", 12, "terminalId", 8, "terminalType", 10, "merchantId", 15,
                "acquirerId", 10, "issuerId", 10, "declineReason", 100, "authCode", 6)
                .forEach((field, max) -> result.add(new Invalid(field, "X".repeat(max + 1), Integer.toString(max))));
        Map.of("stan", 6, "pan", 16, "processingCode", 6, "currencyCode", 3, "mcc", 4)
                .forEach((field, length) -> {
                    result.add(new Invalid(field, "1".repeat(length - 1), ""));
                    result.add(new Invalid(field, "1".repeat(length + 1), ""));
                    result.add(new Invalid(field, "X".repeat(length), ""));
                });
        result.add(new Invalid("amount", 0, "greater than 0"));
        result.add(new Invalid("amount", -1, "greater than 0"));
        result.add(new Invalid("acquiringFee", -1, "greater than or equal to 0"));
        result.add(new Invalid("processingTimeMs", -1, "greater than or equal to 0"));
        return result.stream();
    }

    @ParameterizedTest(name = "logger validation {0}")
    @MethodSource("violations")
    void validationReportsSpecificFieldAndConstraint(Invalid invalid) {
        // given — null @NotBlank fields have a different message than null @NotNull fields.
        ObjectNode tx = Data.transaction();
        Data.set(tx, invalid.field(), invalid.value());
        String rule = invalid.value() == null && List.of("mti", "stan", "pan", "processingCode", "currencyCode",
                "terminalId", "merchantId", "mcc", "acquirerId").contains(invalid.field()) ? "blank" : invalid.rule();
        // when
        Response response = Api.post(LOGGER, "/api/internal/log", tx);
        // then
        Checks.error(response, 400, "transaction-logger").body("error", equalTo("Validation error"))
                .body("message", allOf(containsString(invalid.field()), containsString(rule)))
                .body("retryAfterMs", equalTo("0"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"{", "[]", "{\"id\":\"not-a-uuid\"}", "{\"status\":\"UNKNOWN\"}"})
    void malformedBodyHasLoggerOwnership(String body) {
        // given
        String requestId = Data.token(12);
        // when
        Response response = given().spec(LOGGER).header("X-Request-ID", requestId).body(body).when().post("/api/internal/log");
        // then
        Checks.error(response, 400, "transaction-logger").body("error", equalTo("Invalid request body"))
                .body("message", equalTo("Request body is malformed or contains unsupported values"));
    }
}
