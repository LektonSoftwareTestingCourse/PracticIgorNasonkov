package com.processing.api;

import com.processing.api.support.ApiTest;
import com.processing.api.support.Data;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static io.restassured.RestAssured.given;
import static io.restassured.module.jsv.JsonSchemaValidator.matchesJsonSchemaInClasspath;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.*;

class TransactionsApiTest extends ApiTest {
    @Test
    void approvedTransactionReachesSearchAndReservesExactlyOnce() {
        // given — docs/api-spec.md §3 and RouteService.buildTransaction
        var card = createCard();
        var pan = (String) card.get("pan");
        var request = Data.authorization(pan);
        request.remove("issuerId"); // Switch, not the caller, must supply it.

        // when
        var response = given().spec(GATEWAY).body(request).when().post("/api/transactions");

        // then
        response.then().statusCode(200).contentType("application/json")
                .body(matchesJsonSchemaInClasspath("schemas/authorization.json"))
                .body("stan", equalTo(request.get("stan")), "responseCode", equalTo("00"),
                        "status", equalTo("APPROVED"), "rrn", matchesPattern("\\d{12}"),
                        "authCode", matchesPattern("[A-Z0-9]{6}"), "declineReason", nullValue(),
                        "processingTimeMs", greaterThanOrEqualTo(0));
        balance(pan, 49900);
        var rrn = response.jsonPath().getString("rrn");
        await().atMost(DELIVERY_TIMEOUT).pollInterval(POLL_INTERVAL).untilAsserted(() ->
                given().spec(GATEWAY).queryParam("pan", pan).when().get("/api/transactions/search")
                        .then().statusCode(200).body("total", equalTo(1), "transactions", hasSize(1),
                                "transactions.findAll { it.rrn == '" + rrn + "' }.stan",
                                contains(request.get("stan")), "transactions[0].amount", equalTo(100),
                                "transactions[0].status", equalTo("APPROVED"),
                                "transactions[0].issuerId", equalTo("ISS001")));
    }

    @ParameterizedTest(name = "missing {0}")
    @ValueSource(strings = {"mti", "stan", "pan", "processingCode", "amount", "currencyCode",
            "transmissionDateTime", "terminalId", "merchantId", "mcc", "acquirerId"})
    void requiredFieldsAreRejectedByGateway(String field) {
        // given — TransactionRequestValidator.requireValue
        var body = Data.authorization(Data.missingPan());
        body.remove(field);
        // when
        var response = given().spec(GATEWAY).body(body).when().post("/api/transactions");
        // then
        response.then().statusCode(400).body("serviceName", equalTo("gateway"),
                "error", equalTo("VALIDATION_ERROR"), "message", equalTo("Field '" + field + "' is required"),
                "timestamp", notNullValue(), "retryAfterMs", nullValue());
    }

    @ParameterizedTest(name = "{0}={1}")
    @CsvSource({"mti,0200,must be '0100'", "pan,123456789012345,must be exactly 16 digits",
            "pan,12345678901234567,must be exactly 16 digits", "pan,400000AAAAAAAAAA,must be exactly 16 digits",
            "currencyCode,64,must be exactly 3 characters", "currencyCode,6430,must be exactly 3 characters",
            "mcc,541,must be exactly 4 digits", "mcc,54111,must be exactly 4 digits",
            "mcc,ABCD,must be exactly 4 digits", "stan,12345,must be exactly 6 characters",
            "stan,1234567,must be exactly 6 characters", "processingCode,12345,must be exactly 6 characters",
            "processingCode,1234567,must be exactly 6 characters", "terminalId,1234567,must be exactly 8 characters",
            "terminalId,123456789,must be exactly 8 characters", "merchantId,12345678901234,must be exactly 15 characters",
            "merchantId,1234567890123456,must be exactly 15 characters"})
    void malformedFieldsIdentifyTheRule(String field, String value, String rule) {
        // given — TransactionRequestValidator.validate
        var body = Data.authorization(Data.missingPan());
        body.put(field, value);
        // when
        var response = given().spec(GATEWAY).body(body).when().post("/api/transactions");
        // then
        response.then().statusCode(400).body("serviceName", equalTo("gateway"), "error", equalTo("VALIDATION_ERROR"),
                "message", equalTo("Field '" + field + "' " + rule));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1})
    void nonPositiveAmountIsRejected(int amount) {
        // given — Gateway requires > 0, unlike AuthorizationRequest's @PositiveOrZero
        var body = Data.authorization(Data.missingPan());
        body.put("amount", amount);
        // when
        var response = given().spec(GATEWAY).body(body).when().post("/api/transactions");
        // then
        response.then().statusCode(400).body("serviceName", equalTo("gateway"),
                "error", equalTo("VALIDATION_ERROR"), "message", equalTo("Field 'amount' must be > 0"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"{", "", "{\"transmissionDateTime\":\"yesterday\"}"})
    void unreadableJsonHasGatewayError(String body) {
        // given — TransactionValidationFilter catches Jackson IO exceptions
        var request = given().spec(GATEWAY).body(body);
        // when
        var response = request.when().post("/api/transactions");
        // then
        response.then().statusCode(400).body("serviceName", equalTo("gateway"), "error", equalTo("VALIDATION_ERROR"),
                "message", equalTo("Request body must be valid JSON"));
    }

    @Test
    void validationFailureNeverAppearsInSearchOrChangesBalance() {
        // given — Gateway validation precedes forwarding
        var pan = (String) createCard().get("pan");
        var body = Data.authorization(pan);
        body.put("amount", -1);
        // when
        var response = given().spec(GATEWAY).body(body).when().post("/api/transactions");
        // then — during() observes an interval, not merely an immediate empty response
        response.then().statusCode(400).body("serviceName", equalTo("gateway"),
                "message", equalTo("Field 'amount' must be > 0"));
        await().during(ABSENCE_WINDOW).atMost(DELIVERY_TIMEOUT).pollInterval(POLL_INTERVAL).untilAsserted(() -> {
            noTransactions(pan);
            balance(pan, 50000);
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"mti", "stan", "pan", "processingCode", "currencyCode", "terminalId", "merchantId", "mcc", "acquirerId"})
    void blankRequiredFieldNamesItsRule(String field) {
        // given — TransactionRequestValidator rejects blank independently of missing fields
        var body = Data.authorization(Data.missingPan());
        body.put(field, " ");
        // when
        var response = given().spec(GATEWAY).body(body).when().post("/api/transactions");
        // then
        response.then().statusCode(400).body("serviceName", equalTo("gateway"), "error", equalTo("VALIDATION_ERROR"),
                "message", equalTo("Field '" + field + "' is required"));
    }
}
