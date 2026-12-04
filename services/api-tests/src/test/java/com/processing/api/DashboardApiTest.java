package com.processing.api;

import com.processing.api.support.ApiTest;
import com.processing.api.support.Data;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static io.restassured.RestAssured.given;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;

class DashboardApiTest extends ApiTest {
    @Test
    void statsAreConsistentAndIncludeStoredTransactions() {
        // given — DashboardStatsResponse / TransactionService.getStats; no concurrent producers on this stand
        var before = given().spec(GATEWAY).get("/api/dashboard/stats").then().statusCode(200)
                .extract().jsonPath();
        var approved = Data.transaction();
        var declined = Data.transaction();
        declined.put("status", "DECLINED");
        declined.put("declineReason", "CARD_BLOCKED");
        declined.put("authCode", null);
        declined.put("rrn", null);
        store(approved);
        store(declined);
        // when
        var response = given().spec(GATEWAY).when().get("/api/dashboard/stats");
        // then — deltas tolerate unrelated historical data, not concurrent writes
        response.then().statusCode(200).contentType("application/json")
                .body("totalTransactions", equalTo(before.getInt("totalTransactions") + 2),
                        "approvedCount", equalTo(before.getInt("approvedCount") + 1),
                        "declinedCount", equalTo(before.getInt("declinedCount") + 1),
                        "avgProcessingTimeMs", greaterThanOrEqualTo(0f),
                        "transactionsPerMinute", greaterThanOrEqualTo(0));
        var json = response.jsonPath();
        assertThat(json.getInt("approvedCount") + json.getInt("declinedCount"), equalTo(json.getInt("totalTransactions")));
        assertThat(json.getDouble("approvalRate"), closeTo((double) json.getInt("approvedCount") / json.getInt("totalTransactions"), 0.000001));
        assertThat(json.getDouble("totalAmount"), closeTo(before.getDouble("totalAmount") + 200, 0.001));
        assertThat(json.getDouble("averageAmount"), closeTo(Math.floor(json.getDouble("totalAmount") / json.getInt("totalTransactions") + 0.5), 0.001));
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2, 20, 500})
    void recentIsLimitedAndSortedNewestFirst(int limit) {
        // given — TransactionService.getRecent sorts by createdAt DESC
        var first = Data.transaction();
        var second = Data.transaction();
        var latest = given().spec(GATEWAY).queryParam("limit", 1).get("/api/dashboard/recent")
                .then().statusCode(200).extract().jsonPath().getString("[0].createdAt");
        var time = latest == null ? Instant.now() : Instant.parse(latest).plusSeconds(1);
        first.put("createdAt", time.toString());
        second.put("createdAt", time.plusSeconds(1).toString());
        store(first);
        store(second);
        // when
        var response = given().spec(GATEWAY).queryParam("limit", limit).when().get("/api/dashboard/recent");
        // then
        response.then().statusCode(200).body("size()", lessThanOrEqualTo(limit), "[0].id", equalTo(second.get("id")));
        List<String> dates = response.jsonPath().getList("createdAt");
        for (int i = 1; i < dates.size(); i++) {
            assertThat(Instant.parse(dates.get(i)).compareTo(Instant.parse(dates.get(i - 1))), lessThanOrEqualTo(0));
        }
        if (limit > 1) response.then().body("[1].id", equalTo(first.get("id")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"hour", "day"})
    void chartBucketsAggregateOwnedWindowAndExcludeUpperBoundary(String granularity) {
        // given — TransactionService.getCharts: UTC, [from,to), sorted buckets
        var from = Instant.parse("1800-01-01T00:00:00Z").plusSeconds(Long.parseLong(Data.digits(4)) * 86400);
        var first = Data.transaction();
        var second = Data.transaction();
        var excluded = Data.transaction();
        first.put("createdAt", from.toString());
        second.put("createdAt", from.plusSeconds(1).toString());
        second.put("status", "DECLINED");
        excluded.put("createdAt", from.plusSeconds(3600).toString());
        store(first);
        store(second);
        store(excluded);
        // when
        var response = given().spec(GATEWAY).queryParams(Map.of("granularity", granularity,
                "from", from.toString(), "to", from.plusSeconds(3600).toString())).when().get("/api/dashboard/charts");
        // then
        response.then().statusCode(200).body("size()", equalTo(1), "[0].total", equalTo(2),
                "[0].approved", equalTo(1), "[0].declined", equalTo(1), "[0].amount", equalTo(200),
                "[0].timestamp", equalTo(from.toString()));
    }

    @Test
    void emptyChartWindowHasNoBuckets() {
        // given — empty half-open range does not contain records
        var time = Instant.parse("1900-01-01T00:00:00Z");
        // when
        var response = given().spec(GATEWAY).queryParams(Map.of("from", time.toString(), "to", time.toString()))
                .when().get("/api/dashboard/charts");
        // then
        response.then().statusCode(200).body("$", hasSize(0));
    }

    @ParameterizedTest
    @CsvSource({"granularity,minute", "from,yesterday", "to,tomorrow"})
    void invalidChartParameterNamesRule(String field, String value) {
        // given — ChartsFilter format / granularity validation
        var request = given().spec(GATEWAY).queryParam(field, value);
        // when
        var response = request.when().get("/api/dashboard/charts");
        // then
        response.then().statusCode(400).body("serviceName", equalTo("transaction-logger"),
                "message", containsString(field), "error", not(isEmptyOrNullString()));
    }

    @Test
    void invertedChartRangeHasMeaningful400() {
        // given — ChartsFilter @ValidDateRange
        var request = given().spec(GATEWAY).queryParams(Map.of("from", "2026-12-02T00:00:00Z", "to", "2026-12-01T00:00:00Z"));
        // when
        var response = request.when().get("/api/dashboard/charts");
        // then
        response.then().statusCode(400).body("serviceName", equalTo("transaction-logger"), "message", not(isEmptyOrNullString()));
    }
}
