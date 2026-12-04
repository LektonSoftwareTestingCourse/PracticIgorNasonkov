package com.processing.api;

import com.processing.api.support.ApiTest;
import com.processing.api.support.Data;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Map;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.*;
import static org.hamcrest.MatcherAssert.assertThat;

class SimulatorsApiTest extends ApiTest {
    @Test
    void merchantFeeReturnsCalculatedCommissionForOwnSimulation() {
        // given — SimulationService saves fees before dispatch; FeeCalculator uses HALF_EVEN
        createCard();
        var knownIds = given().spec(GATEWAY).queryParam("limit", 500).get("/api/dashboard/recent")
                .then().statusCode(200).extract().jsonPath().getList("id", String.class);
        var merchants = given().spec(MERCHANT).get("/api/simulator/merchants").then().statusCode(200)
                .extract().jsonPath().<Map<String, Object>>getList("$");
        var stan = given().spec(GATEWAY).body(Map.of("count", 1, "tps", 1, "scenario", "grocery"))
                .post("/api/simulator/merchant/run").then().statusCode(200).body("totalSubmitted", equalTo(1))
                .extract().jsonPath().getString("transactions[0].stan");
        var own = new java.util.concurrent.atomic.AtomicReference<Map<String, Object>>();
        org.awaitility.Awaitility.await().atMost(DELIVERY_TIMEOUT).pollInterval(POLL_INTERVAL).untilAsserted(() -> {
            var records = given().spec(GATEWAY).queryParam("limit", 500).get("/api/dashboard/recent")
                    .then().statusCode(200).extract().jsonPath().<Map<String, Object>>getList("$");
            var found = records.stream().filter(tx -> stan.equals(tx.get("stan")) && !knownIds.contains(tx.get("id"))).toList();
            assertThat("own simulator delivery is searchable", found, hasSize(1));
            own.set(found.getFirst());
        });
        var tx = own.get();
        var merchant = merchants.stream().filter(m -> m.get("id").equals(tx.get("merchantId"))).findFirst().orElseThrow();
        var expected = new java.math.BigDecimal(tx.get("amount").toString())
                .multiply(new java.math.BigDecimal(merchant.get("acquiringFee").toString()))
                .setScale(0, java.math.RoundingMode.HALF_EVEN);
        var query = Map.of("transmissionDateTime", tx.get("transmissionDateTime"), "pan", tx.get("pan"),
                "stan", stan, "amount", tx.get("amount"), "terminalId", tx.get("terminalId"));
        // when — use the full key of this run, never a hardcoded pre-existing fee
        var response = given().spec(GATEWAY).body(query).post("/api/simulator/merchant/fee");
        // then
        response.then().statusCode(200).body("acquirerFee", notNullValue());
        assertThat(new java.math.BigDecimal(response.jsonPath().getString("acquirerFee")), comparesEqualTo(expected));
    }

    @ParameterizedTest
    @ValueSource(strings = {"normal", "mixed", "high_value", "night_time", "declines_test"})
    void terminalScenario(String scenario) {
        // given — TerminalScenario, TerminalRunRequest needs tps (spec omission D-03)
        createCard();
        var body = Map.of("count", 1, "scenario", scenario, "tps", 1);
        // when
        var response = given().spec(GATEWAY).body(body).when().post("/api/simulator/terminal/run");
        // then — scenario outcome is random, but conservation of count and response shape is not
        response.then().statusCode(200).body("totalSubmitted", equalTo(1), "transactions", hasSize(1),
                "elapsedMs", greaterThanOrEqualTo(0), "transactions.status", everyItem(oneOf("APPROVED", "DECLINED")));
        assertThat(response.jsonPath().getInt("approved") + response.jsonPath().getInt("declined"), equalTo(1));
    }

    @ParameterizedTest
    @ValueSource(strings = {"grocery", "electronics", "restaurant", "travel"})
    void merchantScenario(String scenario) {
        // given — SimulationController; per-test owned card exists, simulator chooses from all active cards
        createCard();
        var body = Map.of("count", 1, "scenario", scenario, "tps", 1);
        // when
        var response = given().spec(GATEWAY).body(body).when().post("/api/simulator/merchant/run");
        // then
        response.then().statusCode(200).body("totalSubmitted", equalTo(1), "transactions", hasSize(1),
                "transactions.responseCode", everyItem(matchesPattern("\\d{2}")), "elapsedMs", greaterThanOrEqualTo(0));
        assertThat(response.jsonPath().getInt("approved") + response.jsonPath().getInt("declined"), equalTo(1));
    }

    @ParameterizedTest
    @CsvSource({"terminal,count,0", "terminal,count,-1", "terminal,tps,0", "merchant,count,0", "merchant,tps,0"})
    void invalidSimulatorNumber(String service, String field, int value) {
        // given — run DTO @Min(1)
        var body = new java.util.LinkedHashMap<String, Object>(Map.of("count", 1, "tps", 1,
                "scenario", service.equals("terminal") ? "normal" : "grocery"));
        body.put(field, value);
        // when
        var response = given().spec(GATEWAY).body(body).when().post("/api/simulator/" + service + "/run");
        // then
        response.then().statusCode(400).body("serviceName", equalTo(service.equals("terminal") ? "terminal-simulator" : "Merchant acquirer simulator"),
                "message", containsString(field), "error", not(isEmptyOrNullString()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"terminal", "merchant"})
    void unknownScenario(String service) {
        // given — enum JSON conversion, no other invalid field
        var body = Map.of("count", 1, "tps", 1, "scenario", "unknown");
        // when
        var response = given().spec(GATEWAY).body(body).when().post("/api/simulator/" + service + "/run");
        // then
        response.then().statusCode(400).body("serviceName", equalTo(service.equals("terminal") ? "terminal-simulator" : "Merchant acquirer simulator"),
                "message", not(isEmptyOrNullString()), "error", not(isEmptyOrNullString()));
    }

    @Test
    void continuousStartAndStopHaveExplicitEmptyBodies() {
        // given — terminal controller declares ResponseEntity<Void>; stop even if assertion fails
        createCard();
        var body = Map.of("tps", 1, "transactionType", "NORMAL");
        // when
        var response = given().spec(GATEWAY).body(body).when().post("/api/simulator/terminal/start-continuous");
        // then
        try {
            response.then().statusCode(200).body(isEmptyString());
        } finally {
            given().spec(GATEWAY).when().post("/api/simulator/terminal/stop").then().statusCode(200).body(isEmptyString());
        }
    }

    @Test
    void continuousValidationRejectsZeroTps() {
        // given — TerminalStartContinuousRequest
        var body = Map.of("tps", 0, "transactionType", "NORMAL");
        // when
        var response = given().spec(GATEWAY).body(body).when().post("/api/simulator/terminal/start-continuous");
        // then
        response.then().statusCode(400).body("serviceName", equalTo("terminal-simulator"), "message", containsString("tps"));
    }

    @Test
    void merchantFeeNotFoundAndInvalidBody() {
        // given — fee endpoint exists under Gateway merchant/**; list /merchants is not routed
        var body = Data.authorization(Data.missingPan());
        // when
        var response = given().spec(GATEWAY).body(body).when().post("/api/simulator/merchant/fee");
        // then
        response.then().statusCode(404).body("serviceName", equalTo("Merchant acquirer simulator"),
                "error", not(isEmptyOrNullString()), "message", not(isEmptyOrNullString()));
        body.remove("pan");
        given().spec(GATEWAY).body(body).when().post("/api/simulator/merchant/fee").then().statusCode(400)
                .body("serviceName", equalTo("Merchant acquirer simulator"), "message", containsString("pan"));
        given().spec(MERCHANT).when().get("/api/simulator/merchants").then().statusCode(200)
                .body("size()", greaterThanOrEqualTo(1), "id", everyItem(notNullValue()));
    }
}
