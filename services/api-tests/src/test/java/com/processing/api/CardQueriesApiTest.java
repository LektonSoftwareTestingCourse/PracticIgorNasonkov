package com.processing.api;

import com.processing.api.support.ApiTest;
import com.processing.api.support.Data;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.*;

/** A private BIN makes list/bulk assertions independent of the seeded card pool. */
class CardQueriesApiTest extends ApiTest {
    private String mapping() {
        var bin = "7" + Data.digits(5);
        given().spec(CARDS).body(Map.of("bin", bin, "issuerId", "API123")).post("/api/bins")
                .then().statusCode(201).body("bin", equalTo(bin));
        return bin;
    }

    private Map<String, Object> card(String bin) {
        var body = Data.card(100, 200, 1000);
        body.put("bin", bin);
        return given().spec(GATEWAY).body(body).post("/api/cards").then().statusCode(201)
                .body("bin", equalTo(bin), "issuerId", equalTo("API123")).extract().jsonPath().getMap("$");
    }

    private void cleanup(String bin, List<Map<String, Object>> cards) {
        for (var card : cards) given().spec(CARDS).delete("/api/cards/{pan}", card.get("pan"))
                .then().statusCode(204).body(isEmptyString());
        given().spec(CARDS).delete("/api/bins/{bin}", bin).then().statusCode(204).body(isEmptyString());
    }

    static Stream<List<String>> pairs() {
        var fields = List.of("status", "bin", "issuerId", "startDate", "endDate");
        var result = new ArrayList<List<String>>();
        for (int i = 0; i < fields.size(); i++) for (int j = i + 1; j < fields.size(); j++) result.add(List.of(fields.get(i), fields.get(j)));
        return result.stream();
    }

    @ParameterizedTest
    @MethodSource("pairs")
    void eachCardFilterPairSelectsOwnedCard(List<String> fields) {
        // given — all ten pairs of CardController's five filters, private BIN scopes selection
        var bin = mapping();
        var cards = new ArrayList<Map<String, Object>>();
        try {
            var target = card(bin);
            cards.add(target);
            var other = card(bin);
            cards.add(other);
            patch((String) other.get("pan"), Map.of("status", "BLOCKED"));
            var created = java.time.Instant.parse((String) target.get("createdAt"));
            var values = Map.<String, Object>of("status", "ACTIVE", "bin", bin, "issuerId", "API123",
                    "startDate", created.minusSeconds(1).toString(), "endDate", created.plusSeconds(1).toString());
            var query = new LinkedHashMap<String, Object>();
            query.put("bin", bin);
            for (var field : fields) query.put(field, values.get(field));
            // when
            var response = given().spec(GATEWAY).queryParams(query).when().get("/api/cards");
            // then — pairs without status can legitimately include both owned cards
            response.then().statusCode(200).body("cards.findAll { it.pan == '" + target.get("pan") + "' }.id", contains(target.get("id")),
                    "cards.bin", everyItem(equalTo(bin)), "total", greaterThanOrEqualTo(1));
            if (fields.contains("status")) response.then().body("total", equalTo(1), "cards", hasSize(1));
        } finally { cleanup(bin, cards); }
    }

    @ParameterizedTest
    @CsvSource({"1,0,1", "1,1,1", "2,0,2", "1,2,0", "10000,0,2"})
    void cardPaginationAndEmptyPage(int limit, int offset, int size) {
        // given — CardController offset is a row offset; maximum configured page size=10000
        var bin = mapping();
        var cards = new ArrayList<Map<String, Object>>();
        try {
            cards.add(card(bin));
            cards.add(card(bin));
            // when
            var response = given().spec(GATEWAY).queryParams(Map.of("bin", bin, "limit", limit, "offset", offset)).when().get("/api/cards");
            // then
            response.then().statusCode(200).body("total", equalTo(2), "cards", hasSize(size), "cards.bin", everyItem(equalTo(bin)));
        } finally { cleanup(bin, cards); }
    }

    @Test
    void bulkByOwnedBinUpdatesExactlyItsCardsAndEmptySelectionUpdatesNone() {
        // given — never bulk-update a seeded BIN
        var bin = mapping();
        var cards = new ArrayList<Map<String, Object>>();
        try {
            cards.add(card(bin));
            cards.add(card(bin));
            // when
            var response = given().spec(GATEWAY).body(Map.of("bins", List.of(bin), "status", "BLOCKED")).when().post("/api/cards/bulk-update");
            // then
            response.then().statusCode(200).body("updated", equalTo(2));
            for (var card : cards) given().spec(CARDS).get("/api/cards/{pan}", card.get("pan"))
                    .then().statusCode(200).body("status", equalTo("BLOCKED"), "bin", equalTo(bin));
            given().spec(GATEWAY).body(Map.of("pans", List.of(Data.missingPan()), "status", "ACTIVE"))
                    .post("/api/cards/bulk-update").then().statusCode(200).body("updated", equalTo(0));
        } finally { cleanup(bin, cards); }
    }
}
