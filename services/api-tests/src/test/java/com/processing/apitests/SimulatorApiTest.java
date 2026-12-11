package com.processing.apitests;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.processing.apitests.support.Api;
import com.processing.apitests.support.Checks;
import com.processing.apitests.support.Data;
import io.restassured.response.Response;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static com.processing.apitests.support.Api.*;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.assertEquals;

/** docs/api-spec.md §4; terminal/merchant controllers and DTOs. */
class SimulatorApiTest {
    @ParameterizedTest
    @ValueSource(strings = {"normal", "mixed", "high_value", "night_time", "declines_test"})
    void terminalSupportsEveryScenario(String scenario) {
        // given — create API data, do not depend on a previous test creating a card.
        freshPan();
        if (scenario.equals("mixed") || scenario.equals("declines_test")) {
            String blocked = freshPan();
            patch(blocked, Data.object().put("status", "BLOCKED"));
        }
        ObjectNode request = Data.object().put("count", 1).put("scenario", scenario).put("tps", 100);
        // when
        Response response = Api.post(GATEWAY, "/api/simulator/terminal/run", request);
        // then
        simulationResult(response, 1);
    }

    @Test
    void terminalRequestRequiresTpsInCurrentDto() {
        // given — absent primitive tps becomes zero and fails @Min(1).
        freshPan();
        ObjectNode request = Data.object().put("count", 1).put("scenario", "normal");
        // when
        Response response = Api.post(GATEWAY, "/api/simulator/terminal/run", request);
        // then
        Checks.error(response, 400, "terminal-simulator").body("message", containsString("tps"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"grocery", "electronics", "restaurant", "travel"})
    void merchantSupportsEveryScenarioAndMccOverride(String scenario) {
        // given
        freshPan();
        ObjectNode request = Data.object().put("count", 1).put("scenario", scenario).put("tps", 100);
        request.putArray("mccCodes").add("5411");
        // when
        Response response = Api.post(GATEWAY, "/api/simulator/merchant/run", request);
        // then
        simulationResult(response, 1);
    }

    private void simulationResult(Response response, int count) {
        response.then().statusCode(200).body("totalSubmitted", equalTo(count))
                .body("approved", greaterThanOrEqualTo(0)).body("declined", greaterThanOrEqualTo(0))
                .body("elapsedMs", greaterThanOrEqualTo(0)).body("transactions", hasSize(count))
                .body("transactions.status", everyItem(oneOf("APPROVED", "DECLINED")))
                .body("transactions.responseCode", everyItem(matchesPattern("[0-9]{2}")));
        assertEquals(count, response.jsonPath().getInt("approved") + response.jsonPath().getInt("declined"));
    }

    @ParameterizedTest
    @CsvSource({"terminal,count,0", "terminal,count,-1", "terminal,tps,0", "terminal,scenario,unknown",
            "merchant,count,0", "merchant,count,-1", "merchant,tps,0", "merchant,scenario,unknown"})
    void invalidSimulatorInputIsOwnedByCorrectService(String simulator, String field, String value) {
        // given
        ObjectNode request = Data.object().put("count", 1).put("tps", 100)
                .put("scenario", simulator.equals("terminal") ? "normal" : "grocery");
        if (field.equals("scenario")) { request.put(field, value); }
        else { request.put(field, Integer.parseInt(value)); }
        // when
        Response response = Api.post(GATEWAY, "/api/simulator/" + simulator + "/run", request);
        // then
        Checks.error(response, 400, simulator.equals("terminal") ? "terminal-simulator" : "Merchant acquirer simulator")
                .body("message", containsString(field.equals("scenario") ? "Scenario" : field));
    }

    @Test
    void merchantMccWithoutMerchantsIs404() {
        // given
        freshPan();
        ObjectNode request = Data.object().put("count", 1).put("scenario", "grocery");
        request.putArray("mccCodes").add("0000");
        // when
        Response response = Api.post(GATEWAY, "/api/simulator/merchant/run", request);
        // then
        Checks.error(response, 404, "Merchant acquirer simulator").body("error", equalTo("Resource not found"));
    }

    @Test
    void continuousStartAndStopHaveExplicitlyEmptyBodies() {
        // given — controller documents ResponseEntity<Void>; always stop even if assertion fails.
        freshPan();
        ObjectNode request = Data.object().put("tps", 1).put("transactionType", "NORMAL");
        try {
            // when
            Response response = Api.post(GATEWAY, "/api/simulator/terminal/start-continuous", request);
            // then
            response.then().statusCode(200).body(isEmptyString());
        } finally {
            given().spec(GATEWAY).when().post("/api/simulator/terminal/stop").then().statusCode(200).body(isEmptyString());
        }
    }

    @Test
    void continuousInvalidTpsIs400() {
        // given
        ObjectNode request = Data.object().put("tps", 0).put("transactionType", "NORMAL");
        // when
        Response response = Api.post(GATEWAY, "/api/simulator/terminal/start-continuous", request);
        // then
        Checks.error(response, 400, "terminal-simulator").body("message", containsString("tps"));
    }

    @Test
    void feeLookupForOwnUnsubmittedTransactionIs404() {
        // given — fee lookup participates in Switch's synchronous chain.
        ObjectNode request = Data.authorization(freshPan());
        // when
        Response response = Api.post(GATEWAY, "/api/simulator/merchant/fee", request);
        // then
        Checks.error(response, 404, "Merchant acquirer simulator").body("error", equalTo("Resource not found"));
    }

    @Test
    void feeMissingRequiredFieldsIs400() {
        // given
        ObjectNode request = Data.authorization(freshPan()); request.remove("stan");
        // when
        Response response = Api.post(GATEWAY, "/api/simulator/merchant/fee", request);
        // then
        Checks.error(response, 400, "Merchant acquirer simulator").body("message", containsString("stan"));
    }
}
