package com.processing.api;

import com.processing.api.support.ApiTest;
import com.processing.api.support.Data;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.*;

class InternalValidationApiTest extends ApiTest {
    @ParameterizedTest
    @CsvSource({"amount,0", "amount,-1", "rrn,12345678901", "rrn,1234567890123", "rrn,ABCDEFGHIJKL",
            "pan,123456789012345", "pan,12345678901234567", "pan,AAAAAAAAAAAAAAAA"})
    void directRollbackInvalidFieldIs400(String field, String value) {
        // given — RollbackRequest @Positive / @Rrn / @Pan
        var body = new java.util.LinkedHashMap<String, Object>(Data.rollback(Data.missingPan(), 100, Data.digits(12)));
        body.put(field, field.equals("amount") ? Integer.valueOf(value) : value);
        // when
        var response = given().spec(AUTH).body(body).when().post("/api/internal/rollback");
        // then
        response.then().statusCode(400).body("serviceName", equalTo("authorization"), "error", equalTo("Validation error"), "message", containsString(field));
    }

    @org.junit.jupiter.api.Test
    void authorizationValidationMustIdentifyFieldAndRule() {
        // given — practice requires actionable validation errors
        var body = Data.authorization(Data.missingPan());
        body.put("stan", "12345");
        // when
        var response = given().spec(AUTH).body(body).when().post("/api/internal/authorize");
        // then — do not accept an anonymous Bad Request
        response.then().statusCode(400).body("message", allOf(containsString("stan"), not(isEmptyOrNullString())));
    }

    @ParameterizedTest
    @ValueSource(strings = {"mti", "stan", "pan", "processingCode", "amount", "currencyCode", "transmissionDateTime",
            "terminalId", "merchantId", "mcc", "acquirerId", "issuerId"})
    void directAuthorizationMissingFieldIs400(String field) {
        // given — AuthorizationRequest Jakarta constraints, separate from Gateway validation
        var body = Data.authorization(Data.missingPan());
        body.remove(field);
        // when
        var response = given().spec(AUTH).body(body).when().post("/api/internal/authorize");
        // then — shared ErrorResponse contract with source and offending field
        response.then().statusCode(400).body("serviceName", equalTo("authorization"), "error", equalTo("Validation error"),
                "message", containsString(field));
    }

    @ParameterizedTest
    @CsvSource({"mti,123", "mti,12345", "stan,12345", "stan,1234567", "pan,123456789012345",
            "pan,12345678901234567", "processingCode,12345", "processingCode,1234567", "currencyCode,64",
            "currencyCode,6430", "terminalId,1234567", "terminalId,123456789", "merchantId,12345678901234",
            "merchantId,1234567890123456", "mcc,123", "mcc,12345", "amount,-1"})
    void directAuthorizationInvalidFieldIs400(String field, String value) {
        // given — @ExactSize and @PositiveOrZero in internal DTO
        var body = Data.authorization(Data.missingPan());
        body.put(field, field.equals("amount") ? Integer.valueOf(value) : value);
        // when
        var response = given().spec(AUTH).body(body).when().post("/api/internal/authorize");
        // then
        response.then().statusCode(400).body("serviceName", equalTo("authorization"), "error", equalTo("Validation error"),
                "message", containsString(field));
    }

    @ParameterizedTest
    @ValueSource(strings = {"pan", "amount", "rrn"})
    void directRollbackMissingFieldIs400(String field) {
        // given — RollbackRequest mandatory fields
        var body = new java.util.LinkedHashMap<>(Data.rollback(Data.missingPan(), 100, Data.digits(12)));
        body.remove(field);
        // when
        var response = given().spec(AUTH).body(body).when().post("/api/internal/rollback");
        // then
        response.then().statusCode(400).body("serviceName", equalTo("authorization"), "error", equalTo("Validation error"),
                "message", containsString(field));
    }

    @ParameterizedTest
    @ValueSource(strings = {"authorize", "rollback"})
    void malformedInternalJsonHas400(String operation) {
        // given — Spring Jackson decoding, before controller invocation
        var request = given().spec(AUTH).body("{");
        // when
        var response = request.when().post("/api/internal/" + operation);
        // then
        response.then().statusCode(400).body("serviceName", equalTo("authorization"), "error", equalTo("Validation error"),
                "message", not(isEmptyOrNullString()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"400004", "999999"})
    void directRouteDeclineHasCodeAndReason(String bin) {
        // given — known BIN/missing card versus unknown BIN
        var body = Data.authorization(bin + Data.digits(10));
        // when
        var response = given().spec(SWITCH).body(body).when().post("/api/internal/route");
        // then
        response.then().statusCode(200).body("stan", equalTo(body.get("stan")), "responseCode", equalTo("14"),
                "declineReason", equalTo("CARD_NOT_FOUND"), "status", equalTo("DECLINED"));
    }
}
