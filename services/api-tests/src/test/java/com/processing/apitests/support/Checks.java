package com.processing.apitests.support;

import io.restassured.response.Response;
import io.restassured.response.ValidatableResponse;

import static io.restassured.module.jsv.JsonSchemaValidator.matchesJsonSchemaInClasspath;
import static org.hamcrest.Matchers.*;

public final class Checks {
    private Checks() { }

    /** Current Authorization implementation echoes the request MTI (0100 in our fixtures). */
    public static ValidatableResponse approved(Response response, String stan) {
        return response.then().log().ifValidationFails().statusCode(200).contentType("application/json")
                .body(matchesJsonSchemaInClasspath("schemas/authorization-response.json"))
                .body("mti", equalTo("0100")).body("stan", equalTo(stan))
                .body("responseCode", equalTo("00")).body("status", equalTo("APPROVED"))
                .body("rrn", matchesPattern("[0-9]{12}"))
                .body("authCode", matchesPattern("[A-Z0-9]{6}"))
                .body("declineReason", nullValue()).body("containsKey('declineReason')", equalTo(true))
                .body("processingTimeMs", greaterThanOrEqualTo(0));
    }

    /** Authorization echoes MTI; Switch-generated failures use 0110. Every caller chooses explicitly. */
    public static ValidatableResponse declined(Response response, int http, String stan, String code, String reason,
                                               String mti) {
        return response.then().statusCode(http).contentType("application/json")
                .body("stan", equalTo(stan))
                .body("status", equalTo("DECLINED")).body("responseCode", equalTo(code))
                .body("declineReason", equalTo(reason)).body("rrn", nullValue()).body("authCode", nullValue())
                .body("processingTimeMs", greaterThanOrEqualTo(0)).body("mti", equalTo(mti));
    }

    public static ValidatableResponse error(Response response, int status, String service) {
        return errorEnvelope(response, status, service).body("message", not(isEmptyOrNullString()));
    }

    /** Object-level date-range errors currently have an empty message, unlike other errors. */
    public static ValidatableResponse errorEnvelope(Response response, int status, String service) {
        return response.then().statusCode(status).contentType("application/json")
                .body("serviceName", equalTo(service)).body("error", not(isEmptyOrNullString()))
                .body("timestamp", notNullValue());
    }

    public static ValidatableResponse springBadRequest(Response response, String path) {
        return response.then().statusCode(400).contentType("application/json")
                .body("status", equalTo(400)).body("error", equalTo("Bad Request"))
                .body("path", equalTo(path)).body("timestamp", notNullValue())
                .body("containsKey('message')", equalTo(false));
    }
}
