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
import static org.hamcrest.Matchers.*;

/** Validation is tested on internal ports as well: Gateway checks cannot stand in for it. */
class InternalValidationApiTest {
    record Invalid(String field, Object value, String rule) { }

    static Stream<Invalid> authorizationViolations() {
        List<Invalid> result = new ArrayList<>();
        for (String field : List.of("mti", "stan", "pan", "processingCode", "currencyCode", "terminalId",
                "merchantId", "mcc", "acquirerId", "issuerId")) {
            result.add(new Invalid(field, null, "blank"));
            result.add(new Invalid(field, "", "blank"));
            result.add(new Invalid(field, " ", "blank"));
        }
        Map.of("mti", 4, "stan", 6, "pan", 16, "processingCode", 6, "currencyCode", 3,
                "terminalId", 8, "merchantId", 15, "mcc", 4).forEach((field, length) -> {
                    result.add(new Invalid(field, "1".repeat(length - 1), Integer.toString(length)));
                    result.add(new Invalid(field, "1".repeat(length + 1), Integer.toString(length)));
                });
        result.add(new Invalid("amount", null, "null"));
        result.add(new Invalid("amount", -1, "0"));
        result.add(new Invalid("transmissionDateTime", null, "null"));
        return result.stream();
    }

    @ParameterizedTest
    @MethodSource("authorizationViolations")
    void authorizationDtoViolationsReturnSpringBadRequest(Invalid invalid) {
        // given — docs/api-spec.md §7 + AuthorizationRequest annotations.
        ObjectNode request = Data.internalAuthorization(freshPan());
        Data.set(request, invalid.field(), invalid.value());
        // when
        Response response = Api.post(AUTH, "/api/internal/authorize", request);
        // then — current default Spring body does not include field-level messages.
        Checks.springBadRequest(response, "/api/internal/authorize");
    }

    @Test
    void directAuthorizationUnknownCardHas404WithDomainCodeAndReason() {
        // given
        ObjectNode request = Data.internalAuthorization("400000" + Data.digits(10));
        // when
        Response response = Api.post(AUTH, "/api/internal/authorize", request);
        // then
        Checks.declined(response, 404, request.path("stan").asText(), "14", "CARD_NOT_FOUND", "0100");
    }

    @ParameterizedTest
    @ValueSource(strings = {"rrn", "pan", "amount"})
    void authorizationRollbackRequiresEachField(String field) {
        // given
        ObjectNode request = Data.rollback(freshPan(), Data.digits(12), 100); request.remove(field);
        // when
        Response response = Api.post(AUTH, "/api/internal/rollback", request);
        // then
        Checks.springBadRequest(response, "/api/internal/rollback");
    }

    @ParameterizedTest
    @ValueSource(strings = {"{", "[]"})
    void switchRejectsMalformedJson(String body) {
        // given
        String trace = Data.token(12);
        // when
        Response response = io.restassured.RestAssured.given().spec(SWITCH).header("X-Request-ID", trace)
                .body(body).when().post("/api/internal/route");
        // then
        response.then().statusCode(400).body("path", equalTo("/api/internal/route"))
                .body("error", equalTo("Bad Request"));
    }
}
