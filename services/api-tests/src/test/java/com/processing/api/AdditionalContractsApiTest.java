package com.processing.api;

import com.processing.api.support.ApiTest;
import com.processing.api.support.Data;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.YearMonth;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.*;

class AdditionalContractsApiTest extends ApiTest {
    @ParameterizedTest
    @ValueSource(ints = {-1, 0, 1})
    void expiryLastDayBoundary(int dayOffset) {
        // given — expiryDate MMYY; authorization accepts the last day of the month in UTC
        var card = createCard();
        var pan = (String) card.get("pan");
        var expiry = YearMonth.parse((String) card.get("expiryDate"), DateTimeFormatter.ofPattern("MMyy"));
        var body = Data.authorization(pan);
        body.put("transmissionDateTime", expiry.atEndOfMonth().plusDays(dayOffset).atStartOfDay().toInstant(ZoneOffset.UTC).toString());
        // when
        var response = given().spec(AUTH).body(body).when().post("/api/internal/authorize");
        // then
        response.then().statusCode(dayOffset > 0 ? 403 : 200).body("responseCode", equalTo(dayOffset > 0 ? "54" : "00"),
                "declineReason", dayOffset > 0 ? equalTo("CARD_EXPIRED") : nullValue());
        balance(pan, dayOffset > 0 ? 50000 : 49900);
    }

    @ParameterizedTest
    @ValueSource(ints = {49, 50, 51})
    void monthlyAccumulatedBoundary(int secondAmount) {
        // given — day1=100, monthly limit=150; day2 has a fresh daily allowance
        var pan = (String) createCard(100, 150, 1000).get("pan");
        var month = java.time.LocalDate.now(ZoneOffset.UTC).withDayOfMonth(1);
        var first = Data.authorization(pan);
        first.put("transmissionDateTime", month.atStartOfDay().toInstant(ZoneOffset.UTC).toString());
        given().spec(AUTH).body(first).post("/api/internal/authorize").then().statusCode(200).body("responseCode", equalTo("00"));
        var second = Data.authorization(pan);
        second.put("amount", secondAmount);
        second.put("transmissionDateTime", month.plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC).toString());
        // when
        var response = given().spec(AUTH).body(second).when().post("/api/internal/authorize");
        // then
        response.then().statusCode(secondAmount > 50 ? 400 : 200).body("responseCode", equalTo(secondAmount > 50 ? "61" : "00"),
                "declineReason", secondAmount > 50 ? equalTo("EXCEEDS_AMOUNT_LIMIT") : nullValue());
        balance(pan, secondAmount > 50 ? 900 : 900 - secondAmount);
    }

    @Test
    void smallestPositiveAmountAndNullFieldsInResponse() {
        // given — Gateway amount > 0, response optional declineReason must not replace required keys
        var pan = (String) createCard().get("pan");
        var body = Data.authorization(pan);
        body.put("amount", 1);
        // when
        var response = given().spec(GATEWAY).body(body).when().post("/api/transactions");
        // then
        response.then().statusCode(200).body("$", allOf(hasKey("rrn"), hasKey("authCode")),
                "responseCode", equalTo("00"), "rrn", matchesPattern("\\d{12}"), "authCode", matchesPattern("[A-Z0-9]{6}"));
        balance(pan, 49999);
    }

    @ParameterizedTest
    @CsvSource({"99,200,49999", "100,200,50000", "101,400,49900"})
    void rollbackAmountBoundaryAndConflictingRepeat(int amount, int status, int expectedBalance) {
        // given — Reservation.startRollback allows partial rollback but not above reserved amount
        var pan = (String) createCard().get("pan");
        var rrn = Data.digits(12);
        given().spec(GATEWAY).body(Data.reserve(100, rrn)).post("/api/cards/{pan}/reserve", pan)
                .then().statusCode(200).body("availableBalance", equalTo(49900));
        // when
        var response = given().spec(GATEWAY).body(Data.rollback(pan, amount, rrn)).when().post("/api/cards/{pan}/rollback", pan);
        // then
        response.then().statusCode(status);
        if (status == 200) {
            response.then().body("pan", equalTo(pan), "availableBalance", equalTo(expectedBalance));
            given().spec(GATEWAY).body(Data.rollback(pan, 1, rrn)).post("/api/cards/{pan}/rollback", pan)
                    .then().statusCode(409).body("error", equalTo("RollbackAlreadySatisfiedException"), "serviceName", equalTo("card-management"));
        } else response.then().body("serviceName", equalTo("card-management"), "message", containsString("reserved amount"));
        balance(pan, expectedBalance);
    }

    @ParameterizedTest
    @ValueSource(strings = {"bin", "cardholderName", "currencyCode"})
    void nullAndBlankCreateFieldsIdentifyRule(String field) {
        // given — @NotBlank rejects null independently of the empty-string class
        for (Object value : new Object[]{null, "", " "}) {
            var body = Data.card(100, 200, 1000);
            body.put(field, value);
            // when
            var response = given().spec(GATEWAY).body(body).when().post("/api/cards");
            // then
            response.then().statusCode(400).body("serviceName", equalTo("card-management"), "message", containsString(field + ":"));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"mti", "stan", "pan", "processingCode", "amount", "currencyCode", "transmissionDateTime", "terminalId", "merchantId", "mcc", "acquirerId"})
    void gatewayExplicitNullIsRequiredError(String field) {
        // given — TransactionRequestValidator checks null before domain processing
        var body = Data.authorization(Data.missingPan());
        body.put(field, null);
        // when
        var response = given().spec(GATEWAY).body(body).when().post("/api/transactions");
        // then
        response.then().statusCode(400).body("serviceName", equalTo("gateway"), "error", equalTo("VALIDATION_ERROR"),
                "message", equalTo("Field '" + field + "' is required"));
    }

    @ParameterizedTest
    @CsvSource({"status,UNKNOWN", "startDate,yesterday", "endDate,tomorrow", "limit,text", "offset,text", "issuerId,ABCDEFGHIJK"})
    void additionalCardListValidation(String field, String value) {
        // given — Spring conversion / issuerId length <=10
        var request = given().spec(GATEWAY).queryParam(field, value);
        // when
        var response = request.when().get("/api/cards");
        // then
        response.then().statusCode(400).body("serviceName", equalTo("card-management"), "message", containsString(field));
    }

    @ParameterizedTest
    @ValueSource(strings = {"ACTIVE", "BLOCKED", "INACTIVE", "EXPIRED"})
    void patchAllStatusesAndZeroLimits(String status) {
        // given — PatchCardRequest optional values and CardStatus
        var pan = (String) createCard().get("pan");
        // when
        var response = given().spec(GATEWAY).body(Map.of("status", status, "dailyLimit", 0, "monthlyLimit", 0, "availableBalance", 0))
                .when().patch("/api/cards/{pan}", pan);
        // then
        response.then().statusCode(200).body("pan", equalTo(pan), "status", equalTo(status),
                "dailyLimit", equalTo(0), "monthlyLimit", equalTo(0), "availableBalance", equalTo(0));
    }

    @Test
    void emptyPatchPreservesAllFields() {
        // given — omitted/null PATCH fields are not resets
        var card = createCard();
        var pan = (String) card.get("pan");
        var body = new LinkedHashMap<String, Object>();
        body.put("status", null);
        body.put("dailyLimit", null);
        // when
        var response = given().spec(GATEWAY).body(body).when().patch("/api/cards/{pan}", pan);
        // then
        response.then().statusCode(200).body("pan", equalTo(pan), "status", equalTo(card.get("status")),
                "dailyLimit", equalTo(card.get("dailyLimit")), "monthlyLimit", equalTo(card.get("monthlyLimit")),
                "availableBalance", equalTo(card.get("availableBalance")), "cardholderName", equalTo(card.get("cardholderName")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"transmissionDateTime", "pan", "stan", "terminalId"})
    void missingFeeFieldIdentifiesRule(String field) {
        // given — AcquirerFeeRequest mandatory fields, amount optional
        var body = Data.authorization(Data.missingPan());
        body.remove(field);
        // when
        var response = given().spec(GATEWAY).body(body).when().post("/api/simulator/merchant/fee");
        // then
        response.then().statusCode(400).body("serviceName", equalTo("Merchant acquirer simulator"), "message", containsString(field));
    }

    @ParameterizedTest
    @ValueSource(strings = {"terminal", "merchant"})
    void omittedSimulatorTpsUsesDefault(String service) {
        // given — both current DTOs default omitted tps to 100
        createCard();
        var body = Map.of("count", 1, "scenario", service.equals("terminal") ? "normal" : "grocery");
        // when
        var response = given().spec(GATEWAY).body(body).when().post("/api/simulator/" + service + "/run");
        // then
        response.then().statusCode(200).body("totalSubmitted", equalTo(1), "transactions", hasSize(1));
    }

    @Test
    void explicitMccOverridesScenarioAndUnknownMccReturns404() {
        // given — SimulationController documents mccCodes precedence, even with another scenario
        createCard();
        var knownIds = given().spec(GATEWAY).queryParam("limit", 500).get("/api/dashboard/recent")
                .then().statusCode(200).extract().jsonPath().getList("id", String.class);
        var body = Map.of("count", 1, "tps", 1, "scenario", "travel", "mccCodes", List.of("5411"));
        // when
        var response = given().spec(GATEWAY).body(body).when().post("/api/simulator/merchant/run");
        // then — own STAN correlates search; merchant list determines the expected MCC
        response.then().statusCode(200).body("totalSubmitted", equalTo(1), "transactions", hasSize(1));
        var stan = response.jsonPath().getString("transactions[0].stan");
        org.awaitility.Awaitility.await().atMost(DELIVERY_TIMEOUT).pollInterval(POLL_INTERVAL).untilAsserted(() -> {
            var rows = given().spec(GATEWAY).queryParam("limit", 500).get("/api/dashboard/recent").then().statusCode(200)
                    .extract().jsonPath().<Map<String, Object>>getList("$");
            var own = rows.stream().filter(row -> stan.equals(row.get("stan")) && !knownIds.contains(row.get("id"))).toList();
            org.hamcrest.MatcherAssert.assertThat(own, hasSize(1));
            org.hamcrest.MatcherAssert.assertThat(own.getFirst().get("mcc"), equalTo("5411"));
        });
        given().spec(GATEWAY).body(Map.of("count", 1, "tps", 1, "scenario", "grocery", "mccCodes", List.of("9999")))
                .post("/api/simulator/merchant/run").then().statusCode(404)
                .body("serviceName", equalTo("Merchant acquirer simulator"), "message", not(isEmptyOrNullString()));
    }
}
