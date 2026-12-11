package com.processing.apitests;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.processing.apitests.support.Api;
import com.processing.apitests.support.Checks;
import com.processing.apitests.support.Data;
import io.restassured.response.Response;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static com.processing.apitests.support.Api.*;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.*;

/** Regression checks for Gateway validation and Switch normalization, including known contract gaps. */
class TransactionValidationApiTest {
    record Violation(String field, Object value, String rule, boolean omitted) {
        Violation(String field, Object value, String rule) { this(field, value, rule, false); }
    }

    static Stream<Violation> invalidRequests() {
        List<Violation> cases = new ArrayList<>();
        for (String field : List.of("mti", "stan", "pan", "processingCode", "amount", "currencyCode",
                "transmissionDateTime", "terminalId", "merchantId", "mcc", "acquirerId")) {
            cases.add(new Violation(field, null, "required"));
            cases.add(new Violation(field, null, "required", true));
            if (!List.of("amount", "transmissionDateTime").contains(field)) {
                cases.add(new Violation(field, "", "required"));
                cases.add(new Violation(field, "   ", "required"));
            }
        }
        Map<String, Integer> lengths = Map.of("pan", 16, "currencyCode", 3, "mcc", 4);
        lengths.forEach((field, length) -> {
            cases.add(new Violation(field, "1".repeat(length - 1), Integer.toString(length)));
            cases.add(new Violation(field, "1".repeat(length + 1), Integer.toString(length)));
        });
        cases.add(new Violation("mti", "0200", "0100"));
        cases.add(new Violation("mti", "010", "0100"));
        cases.add(new Violation("mti", "01000", "0100"));
        cases.add(new Violation("pan", "A" + Data.digits(15), "digits"));
        cases.add(new Violation("mcc", "54A1", "digits"));
        cases.add(new Violation("amount", 0, "> 0"));
        cases.add(new Violation("amount", -1, "> 0"));
        return cases.stream();
    }

    @ParameterizedTest(name = "Gateway rejects {0}")
    @MethodSource("invalidRequests")
    void gatewayRejectsOneViolationWithFieldAndRule(Violation violation) {
        // given — own card ensures missed validation cannot masquerade as CARD_NOT_FOUND.
        String pan = freshPan();
        ObjectNode request = Data.authorization(pan);
        if (violation.omitted()) { request.remove(violation.field()); }
        else { Data.set(request, violation.field(), violation.value()); }
        // when
        Response response = Api.post(GATEWAY, "/api/transactions", request);
        // then — Gateway must own validation failures, not an arbitrary downstream service.
        Checks.error(response, 400, "gateway").body("error", equalTo("VALIDATION_ERROR"))
                .body("message", allOf(containsString(violation.field()), containsString(violation.rule())));
        balance(pan, 10000);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "{", "[]", "null", "{\"amount\":true}"})
    void malformedOrMissingJsonHasGatewayError(String body) {
        // given
        String trace = Data.token(12);
        // when
        Response response = given().spec(GATEWAY).header("X-Request-ID", trace).body(body)
                .when().post("/api/transactions");
        // then
        Checks.error(response, 400, "gateway").body("error", equalTo("VALIDATION_ERROR"))
                .body("message", oneOf("Request body must be valid JSON", "Request body is required"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"POS", "ATM", "ECOM", "omitted"})
    void optionalTerminalTypeAndMinimumPositiveAmount(String type) {
        // given
        String pan = freshPan();
        ObjectNode request = Data.authorization(pan).put("amount", 1);
        if (type.equals("omitted")) { request.remove("terminalType"); }
        else { request.put("terminalType", type); }
        // when
        Response response = Api.post(GATEWAY, "/api/transactions", request);
        // then
        Checks.approved(response, request.path("stan").asText());
        balance(pan, 9999);
    }

    @ParameterizedTest
    @ValueSource(strings = {"UNKNOWN", "pos", ""})
    void terminalTypeCurrentlyAcceptsValuesOutsideSpecification(String type) {
        // given — current DTO uses an unconstrained String, not an enum.
        String pan = freshPan();
        ObjectNode request = Data.authorization(pan).put("terminalType", type);
        // when
        Response response = Api.post(GATEWAY, "/api/transactions", request);
        // then
        Checks.approved(response, request.path("stan").asText());
        balance(pan, 9900);
        eventuallyStored(pan, request.path("stan").asText());
        search(pan).then().body("transactions[0].terminalType", equalTo(type));
    }

    @ParameterizedTest
    @CsvSource({"stan,5", "stan,7", "processingCode,5", "processingCode,7"})
    void invalidInternalLengthsAreRejectedByAuthorization(String field, int length) {
        // given — Authorization owns these constraints; avoid poisoning Switch's shared circuit breaker.
        String pan = freshPan();
        ObjectNode request = Data.internalAuthorization(pan).put(field, "1".repeat(length));
        // when
        Response response = Api.post(AUTH, "/api/internal/authorize", request);
        // then — invalid input must not reserve funds or interfere with unrelated approvals.
        Checks.springBadRequest(response, "/api/internal/authorize");
        balance(pan, 10000);
    }

    @ParameterizedTest
    @CsvSource({"terminalId,7,8", "terminalId,9,8", "merchantId,14,15", "merchantId,16,15"})
    void switchNormalizesIdentifiersBeforeAuthorization(String field, int length, int normalizedLength) {
        // given — this is accepted input in the current implementation, not a Gateway 400.
        String pan = freshPan();
        String value = "1".repeat(length);
        String expected = length < normalizedLength ? value + "0".repeat(normalizedLength - length)
                : value.substring(0, normalizedLength);
        ObjectNode request = Data.authorization(pan).put(field, value);
        // when
        Response response = Api.post(GATEWAY, "/api/transactions", request);
        // then — verify both the debit and the normalized wire value in HTTP storage.
        Checks.approved(response, request.path("stan").asText());
        balance(pan, 9900);
        eventuallyStored(pan, request.path("stan").asText());
        search(pan).then().body("transactions[0]." + field, equalTo(expected));
    }

    @ParameterizedTest
    @ValueSource(strings = {"not-a-date", "2026-13-01T00:00:00Z"})
    void invalidDateCannotBeDeserialized(String date) {
        // given
        ObjectNode request = Data.authorization(freshPan()).put("transmissionDateTime", date);
        // when
        Response response = Api.post(GATEWAY, "/api/transactions", request);
        // then — malformed JSON type/date shares the documented deserialization message.
        Checks.error(response, 400, "gateway").body("message", equalTo("Request body must be valid JSON"));
    }
}
