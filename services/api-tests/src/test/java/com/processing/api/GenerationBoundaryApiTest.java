package com.processing.api;

import com.processing.api.support.ApiTest;
import com.processing.api.support.Data;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.*;

class GenerationBoundaryApiTest extends ApiTest {
    @Test
    void configuredMaximumCountIsAccepted() {
        // given — CardGeneratorSettings default max generation=10000; private mapping avoids shared bulk writes
        var bin = "6" + Data.digits(5);
        given().spec(CARDS).body(Map.of("bin", bin, "issuerId", "API123")).post("/api/bins")
                .then().statusCode(201).body("bin", equalTo(bin));
        try {
            // when
            var response = given().spec(GATEWAY).body(Map.of("count", 10000, "bins", List.of(bin))).when().post("/api/cards/generate");
            // then
            response.then().statusCode(201).body("generated", equalTo(10000), "cards", hasSize(10000), "cards.bin", everyItem(equalTo(bin)));
            var pans = response.jsonPath().getList("cards.pan", String.class);
            org.hamcrest.MatcherAssert.assertThat(pans.stream().distinct().count(), equalTo(10000L));
        } finally {
            // Generated cards remain test data, but must not pollute simulators' ACTIVE pool.
            given().spec(GATEWAY).body(Map.of("bins", List.of(bin), "status", "BLOCKED")).post("/api/cards/bulk-update")
                    .then().statusCode(200).body("updated", greaterThanOrEqualTo(0));
            given().spec(CARDS).delete("/api/bins/{bin}", bin).then().statusCode(204).body(isEmptyString());
        }
    }
}
