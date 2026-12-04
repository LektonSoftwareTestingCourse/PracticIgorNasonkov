package com.processing.api;

import com.processing.api.support.ApiTest;
import com.processing.api.support.Data;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Stream;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.*;
import static org.hamcrest.MatcherAssert.assertThat;

class SearchApiTest extends ApiTest {
    @ParameterizedTest
    @CsvSource({"1,0,1", "1,1,1", "2,0,2", "2,1,1", "500,0,2", "1,2,0"})
    void paginationBoundary(int limit, int offset, int size) {
        // given — OffsetBasedPageRequest: offset is rows, not pages; unique merchant isolates fixture
        var first = Data.transaction();
        var second = Data.transaction();
        second.put("merchantId", first.get("merchantId"));
        store(first);
        store(second);
        // when
        var response = given().spec(GATEWAY).queryParams(Map.of("merchantId", first.get("merchantId"),
                "limit", limit, "offset", offset)).when().get("/api/transactions/search");
        // then
        response.then().statusCode(200).body("total", equalTo(2), "transactions", hasSize(size),
                "transactions.merchantId", everyItem(equalTo(first.get("merchantId"))));
    }

    static Stream<Map<String, Object>> filterPairs() {
        // Every pair among these eight filters is exercised; each parameter has a single valid value.
        var today = LocalDate.now(ZoneOffset.UTC).toString();
        var filters = new LinkedHashMap<String, Object>();
        filters.put("pan", "fixture");
        filters.put("status", "DECLINED");
        filters.put("dateFrom", today);
        filters.put("dateTo", today);
        filters.put("merchantId", "fixture");
        filters.put("issuerId", "ISS001");
        filters.put("mcc", "5411");
        filters.put("declineReason", "insufficient");
        var entries = filters.entrySet().stream().toList();
        var pairs = Stream.<Map<String, Object>>builder();
        for (int i = 0; i < entries.size(); i++) {
            for (int j = i + 1; j < entries.size(); j++) {
                pairs.add(Map.of(entries.get(i).getKey(), entries.get(i).getValue(),
                        entries.get(j).getKey(), entries.get(j).getValue()));
            }
        }
        return pairs.build();
    }

    @ParameterizedTest(name = "filter pair {0}")
    @MethodSource("filterPairs")
    void eachFilterPairSelectsFixture(Map<String, Object> pair) {
        // given — TransactionSpecification uses AND and PostgreSQL full-text search
        var body = Data.transaction();
        body.put("status", "DECLINED");
        body.put("declineReason", "insufficient funds");
        body.put("authCode", null);
        body.put("rrn", null);
        store(body);
        var filters = new LinkedHashMap<>(pair);
        filters.replaceAll((key, value) -> value.equals("fixture") ? body.get(key) : value);
        // Always scope to unique merchant: no test asserts on someone else's global selection.
        filters.put("merchantId", body.get("merchantId"));
        // when
        var response = given().spec(GATEWAY).queryParams(filters).when().get("/api/transactions/search");
        // then
        response.then().statusCode(200).body("total", equalTo(1), "transactions", hasSize(1),
                "transactions[0].id", equalTo(body.get("id")), "transactions[0].status", equalTo("DECLINED"),
                "transactions[0].declineReason", equalTo("insufficient funds"));
    }

    @ParameterizedTest
    @CsvSource({"pan", "status", "dateFrom", "dateTo", "issuerId", "mcc", "declineReason"})
    void filterExcludesNonmatchingRow(String field) {
        // given — a same-merchant distractor prevents a falsely passing ignored filter
        var target = Data.transaction();
        target.put("status", "DECLINED");
        target.put("declineReason", "insufficient funds");
        target.put("transmissionDateTime", "2025-06-15T12:00:00Z");
        var other = Data.transaction();
        other.put("merchantId", target.get("merchantId"));
        other.put("status", "DECLINED");
        other.put("declineReason", "insufficient funds");
        other.put("transmissionDateTime", target.get("transmissionDateTime"));
        Object value = switch (field) {
            case "dateFrom", "dateTo" -> "2025-06-15";
            case "declineReason" -> "insufficient";
            default -> target.get(field);
        };
        other.put(field.equals("dateFrom") || field.equals("dateTo") ? "transmissionDateTime" : field,
                switch (field) {
                    case "pan" -> Data.missingPan();
                    case "status" -> "APPROVED";
                    case "dateFrom" -> "2025-06-14T23:59:59Z";
                    case "dateTo" -> "2025-06-16T00:00:00Z";
                    case "issuerId" -> "ISS002";
                    case "mcc" -> "5812";
                    default -> "blocked card";
                });
        store(target);
        store(other);
        // when
        var response = given().spec(GATEWAY).queryParam("merchantId", target.get("merchantId"))
                .queryParam(field, value).when().get("/api/transactions/search");
        // then
        response.then().statusCode(200).body("total", equalTo(1), "transactions", hasSize(1),
                "transactions[0].id", equalTo(target.get("id")));
    }

    @ParameterizedTest
    @CsvSource({"limit,0", "limit,-1", "limit,501", "offset,-1", "status,UNKNOWN",
            "dateFrom,yesterday", "dateTo,tomorrow"})
    void invalidSearchParameter(String field, String value) {
        // given — TransactionFilter annotations and Spring conversion
        var request = given().spec(GATEWAY).queryParam(field, value);
        // when
        var response = request.when().get("/api/transactions/search");
        // then
        response.then().statusCode(400).body("serviceName", equalTo("transaction-logger"),
                "error", equalTo("Validation error"), "message", containsString(field), "retryAfterMs", equalTo("0"));
    }

    @Test
    @org.junit.jupiter.api.Tag("specification")
    void invertedDateRangeIsInvalid() {
        // given — @ValidDateRange; class-level error must be meaningful, not empty
        var request = given().spec(GATEWAY).queryParam("dateFrom", "2026-12-02").queryParam("dateTo", "2026-12-01");
        // when
        var response = request.when().get("/api/transactions/search");
        // then
        response.then().statusCode(400).body("serviceName", equalTo("transaction-logger"),
                "error", equalTo("Validation error"), "message", not(isEmptyOrNullString()));
    }

    @Test
    void noMatchesAndCsvExport() {
        // given — optional export endpoint discovered in controller / Gateway wildcard route
        var body = Data.transaction();
        store(body);
        noTransactions(Data.missingPan());
        // when — CSV ignores pagination, but not filtering
        var response = given().spec(GATEWAY).accept("text/csv").queryParam("merchantId", body.get("merchantId"))
                .queryParam("limit", 1).queryParam("offset", 1).when().get("/api/transactions/export");
        // then
        response.then().statusCode(200).header("Content-Type", containsString("text/csv"))
                .header("Content-Disposition", equalTo("attachment; filename=\"transactions.csv\""))
                .body(containsString((String) body.get("id")), containsString((String) body.get("pan")));
        assertThat(response.asString().lines().count(), equalTo(2L));
    }

    @ParameterizedTest
    @CsvSource({"limit,0", "limit,501", "offset,-1", "status,UNKNOWN", "dateFrom,yesterday", "dateTo,tomorrow"})
    void exportUsesSameValidationAsSearch(String field, String value) {
        // given — TransactionController.exportCsv validates TransactionFilter before exporting
        var request = given().spec(GATEWAY).accept("*/*").queryParam(field, value);
        // when
        var response = request.when().get("/api/transactions/export");
        // then
        response.then().statusCode(400).body("serviceName", equalTo("transaction-logger"),
                "error", equalTo("Validation error"), "message", containsString(field));
    }
}
