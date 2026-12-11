package com.processing.apitests;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.processing.apitests.support.Api;
import com.processing.apitests.support.Checks;
import com.processing.apitests.support.Data;
import com.processing.apitests.support.Pairwise;
import io.restassured.response.Response;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import java.util.stream.Stream;

import static com.processing.apitests.support.Api.*;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.*;

/** TransactionFilter and TransactionSpecification supplement docs/api-spec.md §3. */
class SearchApiTest {
    private static final String SEARCH = "/api/transactions/search";
    static Stream<Integer> combinations() { return Pairwise.binaryRows(9); }

    @ParameterizedTest(name = "pairwise binary row {0}")
    @MethodSource("combinations")
    void pairwiseFiltersAndPaginationAreApplied(int row) {
        // given — PAN is always an isolation anchor, other nine factors have pairwise levels.
        ObjectNode target = Data.transaction().put("status", "DECLINED").put("declineReason", "insufficient funds");
        stored(target);
        ObjectNode other = target.deepCopy().put("id", java.util.UUID.randomUUID().toString())
                .put("status", "APPROVED").putNull("declineReason").put("mcc", "5812")
                .put("merchantId", Data.token(15)).put("issuerId", Data.token(8));
        stored(other);
        String today = LocalDate.now(ZoneOffset.UTC).toString();
        Map<String, Object> query = new HashMap<>();
        query.put("pan", target.path("pan").asText());
        String[] names = {"status", "dateFrom", "dateTo", "merchantId", "issuerId", "mcc", "declineReason"};
        Object[] values = {"DECLINED", today, today, target.path("merchantId").asText(),
                target.path("issuerId").asText(), "5411", "insufficient"};
        for (int i = 0; i < names.length; i++) { if ((row & (1 << i)) != 0) { query.put(names[i], values[i]); } }
        int limit = (row & 128) == 0 ? 1 : 2;
        int offset = (row & 256) == 0 ? 0 : 1;
        query.put("limit", limit); query.put("offset", offset);
        boolean discriminatingFilter = (row & (1 | 8 | 16 | 32 | 64)) != 0;
        int total = discriminatingFilter ? 1 : 2;
        // when
        Response response = given().spec(GATEWAY).queryParams(query).when().get(SEARCH);
        // then — total counts before pagination, page size after pagination.
        response.then().statusCode(200).body("total", equalTo(total))
                .body("transactions", hasSize(Math.max(0, Math.min(limit, total - offset))))
                .body("transactions.pan", everyItem(equalTo(target.path("pan").asText())));
        if (discriminatingFilter && offset == 0) {
            response.then().body("transactions[0].id", equalTo(target.path("id").asText()));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"pan", "merchantId", "issuerId", "mcc", "status", "declineReason", "dateFrom", "dateTo"})
    void individualFilterExcludesOwnNonMatchingRecord(String field) {
        // given
        ObjectNode tx = Data.transaction().put("status", "DECLINED").put("declineReason", "insufficient funds");
        stored(tx);
        Map<String, Object> query = new HashMap<>();
        query.put("pan", tx.path("pan").asText());
        Object nonMatch = switch (field) {
            case "pan" -> Data.unknownPan();
            case "status" -> "APPROVED";
            case "mcc" -> "0000";
            case "declineReason" -> "nonexistentword";
            case "dateFrom" -> LocalDate.now(ZoneOffset.UTC).plusDays(1).toString();
            case "dateTo" -> LocalDate.now(ZoneOffset.UTC).minusDays(1).toString();
            default -> Data.token(10);
        };
        query.put(field, nonMatch);
        // when
        Response response = given().spec(GATEWAY).queryParams(query).when().get(SEARCH);
        // then
        response.then().statusCode(200).body("total", equalTo(0)).body("transactions", hasSize(0));
    }

    @ParameterizedTest
    @CsvSource({"limit,1", "limit,50", "limit,500", "offset,0", "offset,1"})
    void validPaginationBoundaries(String field, int value) {
        // given
        ObjectNode tx = Data.transaction(); stored(tx);
        // when
        Response response = given().spec(GATEWAY).queryParam("pan", tx.path("pan").asText())
                .queryParam(field, value).when().get(SEARCH);
        // then
        response.then().statusCode(200).body("total", equalTo(1))
                .body("transactions", hasSize(field.equals("offset") && value == 1 ? 0 : 1));
    }

    @ParameterizedTest
    @CsvSource({"limit,0", "limit,-1", "limit,501", "offset,-1", "limit,abc", "status,UNKNOWN",
            "dateFrom,not-a-date", "dateTo,2026-13-01"})
    void invalidQueryIs400WithField(String field, String value) {
        // given
        String pan = Data.unknownPan();
        // when
        Response response = given().spec(GATEWAY).queryParam("pan", pan).queryParam(field, value).when().get(SEARCH);
        // then
        Checks.error(response, 400, "transaction-logger").body("message", containsString(field));
    }

    @Test
    void invertedDateRangeIsRejected() {
        // given
        Map<String, Object> query = Map.of("pan", Data.unknownPan(), "dateFrom", "2026-06-02", "dateTo", "2026-06-01");
        // when
        Response response = given().spec(GATEWAY).queryParams(query).when().get(SEARCH);
        // then
        Checks.errorEnvelope(response, 400, "transaction-logger")
                .body("error", equalTo("Validation error")).body("message", equalTo(""))
                .body("retryAfterMs", equalTo("0"));
    }

    @Test
    void dateRangeIncludesWholeEndDayAndNotNextMidnight() {
        // given — exact UTC boundaries, not timestamps dependent on test execution duration.
        ObjectNode first = Data.transaction().put("transmissionDateTime", "2026-06-01T00:00:00Z");
        stored(first);
        ObjectNode last = first.deepCopy().put("id", java.util.UUID.randomUUID().toString())
                .put("transmissionDateTime", "2026-06-01T23:59:59.999Z");
        stored(last);
        ObjectNode next = first.deepCopy().put("id", java.util.UUID.randomUUID().toString())
                .put("transmissionDateTime", "2026-06-02T00:00:00Z");
        stored(next);
        // when
        Response response = given().spec(GATEWAY).queryParam("pan", first.path("pan").asText())
                .queryParam("dateFrom", "2026-06-01").queryParam("dateTo", "2026-06-01").when().get(SEARCH);
        // then
        response.then().statusCode(200).body("total", equalTo(2)).body("transactions", hasSize(2))
                .body("transactions.id", containsInAnyOrder(first.path("id").asText(), last.path("id").asText()));
    }

    @Test
    void defaultPageSizeAndOffsetAre50AndZero() {
        // given
        ObjectNode tx = Data.transaction();
        for (int i = 0; i < 51; i++) {
            ObjectNode item = tx.deepCopy().put("id", java.util.UUID.randomUUID().toString());
            stored(item);
        }
        // when
        Response response = search(tx.path("pan").asText());
        // then
        response.then().statusCode(200).body("total", equalTo(51)).body("transactions", hasSize(50));
    }

    @Test
    void csvExportContainsOwnRecordAndIgnoresPagination() {
        // given
        ObjectNode tx = Data.transaction(); stored(tx);
        // when
        Response response = given().spec(GATEWAY).accept("text/csv").queryParam("pan", tx.path("pan").asText())
                .queryParam("offset", 1).queryParam("limit", 1).when().get("/api/transactions/export");
        // then — TransactionController.export and TransactionCsvWriter.
        response.then().statusCode(200).contentType("text/csv")
                .header("Content-Disposition", equalTo("attachment; filename=\"transactions.csv\""))
                .body(allOf(startsWith("id,mti,stan,rrn,pan,"), containsString(tx.path("id").asText()),
                        containsString(tx.path("pan").asText())));
    }

    @Test
    void invalidExportFilterIsNotSilentlyIgnored() {
        // given
        String pan = Data.unknownPan();
        // when
        Response response = given().spec(GATEWAY).queryParam("pan", pan).queryParam("limit", 0)
                .when().get("/api/transactions/export");
        // then
        Checks.error(response, 400, "transaction-logger").body("message", containsString("limit"));
    }
}
