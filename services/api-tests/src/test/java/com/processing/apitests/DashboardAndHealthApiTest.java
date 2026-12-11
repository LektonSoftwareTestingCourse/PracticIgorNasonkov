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

/** docs/api-spec.md §§1,5; DashboardController; ChartsFilter; ChartBucket. */
class DashboardAndHealthApiTest {
    @Test
    void healthyGatewayReportsAllAuthorizationChainDependencies() {
        // given
        String trace = Data.token(12);
        // when
        Response response = given().spec(GATEWAY).header("X-Request-ID", trace).when().get("/health");
        // then
        response.then().statusCode(200).contentType("application/json").body("status", equalTo("ok"))
                .body("service", equalTo("gateway")).body("version", equalTo("1.0.0"))
                .body("services.switch", equalTo("ok")).body("services.authorization", equalTo("ok"))
                .body("services.cardManagement", equalTo("ok")).body("services.logger", equalTo("ok"));
    }

    @Test
    void statsHaveConsistentCountsAndNonNegativeAggregates() {
        // given
        ObjectNode tx = Data.transaction(); stored(tx);
        // when
        Response response = given().spec(GATEWAY).when().get("/api/dashboard/stats");
        // then — aggregate assertions do not assume an empty shared stack.
        response.then().statusCode(200).body("totalTransactions", greaterThanOrEqualTo(1))
                .body("approvedCount", greaterThanOrEqualTo(1)).body("declinedCount", greaterThanOrEqualTo(0))
                .body("approvalRate", allOf(greaterThanOrEqualTo(0f), lessThanOrEqualTo(1f)))
                .body("totalAmount", greaterThanOrEqualTo(100)).body("averageAmount", greaterThanOrEqualTo(0))
                .body("avgProcessingTimeMs", greaterThanOrEqualTo(0f)).body("transactionsPerMinute", greaterThanOrEqualTo(0));
        assertEquals(response.jsonPath().getLong("totalTransactions"),
                response.jsonPath().getLong("approvedCount") + response.jsonPath().getLong("declinedCount"));
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 20, 500})
    void recentRespectsLimitAndContainsOwnNewestRecord(int limit) {
        // given — future createdAt is allowed by TransactionRequest; above chart fixture years.
        ObjectNode tx = Data.transaction().put("createdAt", java.time.OffsetDateTime.now(java.time.ZoneOffset.UTC)
                .withYear(9999).toInstant().toString());
        stored(tx);
        // when
        Response response = given().spec(GATEWAY).queryParam("limit", limit).when().get("/api/dashboard/recent");
        // then
        response.then().statusCode(200).body("size()", allOf(greaterThanOrEqualTo(1), lessThanOrEqualTo(limit)))
                .body("id", hasItem(tx.path("id").asText()));
        var dates = response.jsonPath().getList("createdAt", String.class);
        for (int i = 1; i < dates.size(); i++) {
            org.junit.jupiter.api.Assertions.assertFalse(java.time.Instant.parse(dates.get(i))
                    .isAfter(java.time.Instant.parse(dates.get(i - 1))), "createdAt DESC");
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, 0, 501})
    void recentInvalidLimit(int limit) {
        // given
        String trace = Data.token(12);
        // when
        Response response = given().spec(GATEWAY).header("X-Request-ID", trace).queryParam("limit", limit)
                .when().get("/api/dashboard/recent");
        // then
        Checks.error(response, 400, "transaction-logger").body("message", containsString("limit"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"hour", "day"})
    void chartsAggregateOwnIsolatedTimeBucket(String granularity) {
        // given — unique future UTC day prevents unrelated records from contaminating aggregates.
        int day = java.util.concurrent.ThreadLocalRandom.current().nextInt(1, 28);
        int year = java.util.concurrent.ThreadLocalRandom.current().nextInt(3000, 9000);
        String date = "%04d-02-%02d".formatted(year, day);
        ObjectNode tx = Data.transaction().put("createdAt", date + "T12:15:00Z"); stored(tx);
        ObjectNode declined = tx.deepCopy().put("id", java.util.UUID.randomUUID().toString())
                .put("status", "DECLINED").put("declineReason", "CARD_BLOCKED").put("amount", 200);
        stored(declined);
        // when
        Response response = given().spec(GATEWAY).queryParam("granularity", granularity)
                .queryParam("from", date + "T00:00:00Z").queryParam("to", date + "T23:59:59Z")
                .when().get("/api/dashboard/charts");
        // then
        response.then().statusCode(200).body("", hasSize(1)).body("[0].total", equalTo(2))
                .body("[0].approved", equalTo(1)).body("[0].declined", equalTo(1)).body("[0].amount", equalTo(300));
    }

    @ParameterizedTest
    @CsvSource({"granularity,week", "from,not-a-date", "to,not-a-date"})
    void chartsInvalidParameter(String field, String value) {
        // given
        String trace = Data.token(12);
        // when
        Response response = given().spec(GATEWAY).header("X-Request-ID", trace).queryParam(field, value)
                .when().get("/api/dashboard/charts");
        // then
        Checks.error(response, 400, "transaction-logger").body("message", containsString(field));
    }

    @Test
    void chartsInvertedIntervalIs400() {
        // given
        String from = "2026-06-02T00:00:00Z";
        // when
        Response response = given().spec(GATEWAY).queryParam("from", from).queryParam("to", "2026-06-01T00:00:00Z")
                .when().get("/api/dashboard/charts");
        // then
        Checks.errorEnvelope(response, 400, "transaction-logger")
                .body("error", equalTo("Validation error")).body("message", equalTo(""))
                .body("retryAfterMs", equalTo("0"));
    }
}
