package com.processing.apitests;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.processing.apitests.support.Api;
import com.processing.apitests.support.Checks;
import com.processing.apitests.support.Data;
import io.restassured.response.Response;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Map;
import java.time.YearMonth;
import java.util.stream.Stream;

import static com.processing.apitests.support.Api.*;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.assertEquals;

/** Regression expectations: CardController, CardServiceImpl and current DTO wire formats. */
class CardsApiTest {
    @Test
    void createAndReadAllDeclaredCardFields() {
        // given
        ObjectNode body = Data.card(10000, 1000, 5000);
        // when
        Response created = Api.post(GATEWAY, "/api/cards", body);
        // then
        String pan = created.then().statusCode(201).body("id", matchesPattern("[0-9a-f-]{36}"))
                .body("pan", matchesPattern("400000[0-9]{10}"))
                .body("bin", equalTo("400000")).body("cardholderName", equalTo(body.path("cardholderName").asText()))
                .body("expiryDate", matchesPattern("[0-9]{4}-(0[1-9]|1[0-2])"))
                .body("status", equalTo("ACTIVE")).body("currencyCode", equalTo("643"))
                .body("dailyLimit", equalTo(1000)).body("monthlyLimit", equalTo(5000))
                .body("availableBalance", equalTo(10000)).body("issuerId", equalTo("ISS001"))
                .body("createdAt", notNullValue()).extract().path("pan");
        YearMonth.parse(created.path("expiryDate"));
        given().spec(GATEWAY).when().get("/api/cards/{pan}", pan).then().statusCode(200)
                .body("id", equalTo(created.path("id"))).body("pan", equalTo(pan))
                .body("availableBalance", equalTo(10000)).body("status", equalTo("ACTIVE"));
    }

    @Test
    void cacheMissThenHitAndPatchInvalidatesCache() {
        // given
        String pan = freshPan();
        // when
        Response first = given().spec(GATEWAY).when().get("/api/cards/{pan}", pan);
        Response second = given().spec(GATEWAY).when().get("/api/cards/{pan}", pan);
        // then — ResponseCachingGatewayFilterFactory; fresh PAN cannot already be cached.
        first.then().statusCode(200).header("X-Cache", equalTo("MISS")).body("pan", equalTo(pan));
        second.then().statusCode(200).header("X-Cache", equalTo("HIT")).body("pan", equalTo(pan));
        patch(pan, Data.object().put("status", "BLOCKED").put("availableBalance", 777));
        given().spec(GATEWAY).when().get("/api/cards/{pan}", pan).then().statusCode(200)
                .header("X-Cache", equalTo("MISS")).body("status", equalTo("BLOCKED"))
                .body("availableBalance", equalTo(777));
    }

    @ParameterizedTest
    @ValueSource(strings = {"ACTIVE", "INACTIVE", "BLOCKED", "EXPIRED"})
    void patchEachSupportedStatus(String status) {
        // given
        String pan = freshPan();
        ObjectNode body = Data.object().put("status", status).put("dailyLimit", 0).put("monthlyLimit", 1);
        // when
        Response response = given().spec(GATEWAY).body(body.toString()).when().patch("/api/cards/{pan}", pan);
        // then
        response.then().statusCode(200).body("pan", equalTo(pan)).body("status", equalTo(status))
                .body("dailyLimit", equalTo(0)).body("monthlyLimit", equalTo(1));
    }

    @Test
    void deleteHasNoResponseBodyAndHidesCardFromReads() {
        // given
        String pan = freshPan();
        // when
        Response response = given().spec(GATEWAY).when().delete("/api/cards/{pan}", pan);
        // then — 204 deliberately has no JSON body; observe deletion via CMS (not cached GET).
        response.then().statusCode(204).body(isEmptyString());
        Response read = given().spec(CARDS).when().get("/api/cards/{pan}", pan);
        Checks.error(read, 404, "card-management").body("error", equalTo("CardNotFoundException"));
    }

    @Test
    void unsupportedDeletedPatchCurrentlyReturns500AndLeavesCardActive() {
        // given — DELETED is internal-only; the public enum cannot deserialize it.
        String pan = freshPan();
        // when
        Response response = given().spec(GATEWAY).body("{\"status\":\"DELETED\"}")
                .when().patch("/api/cards/{pan}", pan);
        // then — known defect: malformed enum is handled by the generic 500 advice.
        Checks.error(response, 500, "card-management")
                .body("error", equalTo("HttpMessageNotReadableException"))
                .body("message", containsString("DELETED"));
        given().spec(CARDS).when().get("/api/cards/{pan}", pan).then().statusCode(200)
                .body("status", equalTo("ACTIVE")).body("availableBalance", equalTo(10000));
    }

    @ParameterizedTest
    @ValueSource(strings = {"get", "patch", "delete", "reserve", "rollback"})
    void missingCardReportsCms404(String operation) {
        // given
        String path = "/api/cards/" + Data.unknownPan();
        // when
        Response response = switch (operation) {
            case "get" -> given().spec(GATEWAY).when().get(path);
            case "delete" -> given().spec(GATEWAY).when().delete(path);
            case "patch" -> given().spec(GATEWAY).body("{}").when().patch(path);
            case "reserve" -> Api.post(GATEWAY, path + "/reserve", Data.reserve(Data.digits(12), 1));
            default -> Api.post(GATEWAY, path + "/rollback", Data.rollback(Data.unknownPan(), Data.digits(12), 1));
        };
        // then
        Checks.error(response, 404, "card-management").body("error", equalTo("CardNotFoundException"));
    }

    @ParameterizedTest
    @CsvSource({"15, false", "17, false", "16, true"})
    void malformedPanIsRejected(int length, boolean alphabetic) {
        // given
        String pan = alphabetic ? "A" + Data.digits(15) : Data.digits(length);
        // when
        Response response = given().spec(GATEWAY).when().get("/api/cards/{pan}", pan);
        // then
        Checks.error(response, 400, "card-management").body("message", containsString("pan"));
    }

    record Invalid(String field, Object value, String rule) { }
    static Stream<Invalid> invalidCreate() {
        return Stream.of(new Invalid("bin", null, "must not be blank"), new Invalid("bin", "", "must not be blank"),
                new Invalid("bin", "12345", "6"), new Invalid("bin", "1234567", "6"),
                new Invalid("bin", "ABCDEF", "digits"),
                new Invalid("cardholderName", null, "must not be blank"), new Invalid("cardholderName", " ", "must not be blank"),
                new Invalid("cardholderName", "Ivan", "uppercase"),
                new Invalid("currencyCode", null, "must not be blank"), new Invalid("currencyCode", "64", "3"),
                new Invalid("currencyCode", "6430", "3"), new Invalid("currencyCode", "ABC", "digits"),
                new Invalid("dailyLimit", -1, "negative"), new Invalid("monthlyLimit", -1, "negative"));
    }

    @ParameterizedTest(name = "create {0}")
    @MethodSource("invalidCreate")
    void createValidationReturnsConstraintMessage(Invalid invalid) {
        // given — one invalid equivalence class per request; DTO + practice requirement §4.
        ObjectNode body = Data.card(10000, 1000, 5000);
        Data.set(body, invalid.field(), invalid.value());
        // when
        Response response = Api.post(GATEWAY, "/api/cards", body);
        // then — CMS returns the first constraint message, without a field name.
        var checked = Checks.error(response, 400, "card-management")
                .body("error", equalTo("MethodArgumentNotValidException"));
        if (invalid.field().equals("bin") && "".equals(invalid.value())) {
            checked.body("message", oneOf("must not be blank", "BIN number must contain exactly 6 digits"));
        } else {
            checked.body("message", containsStringIgnoringCase(invalid.rule()));
        }
    }

    @ParameterizedTest
    @CsvSource({"0,0", "1,1", "1000,5000"})
    void nonNegativeLimitBoundariesAreAccepted(int daily, int monthly) {
        // given
        ObjectNode body = Data.card(10000, daily, monthly);
        // when
        Response response = Api.post(GATEWAY, "/api/cards", body);
        // then
        response.then().statusCode(201).body("dailyLimit", equalTo(daily)).body("monthlyLimit", equalTo(monthly))
                .body("pan", matchesPattern("[0-9]{16}"));
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2})
    void generateCountAndUniquePans(int count) {
        // given
        ObjectNode body = Data.object().put("count", count);
        body.putArray("bins").add("400000");
        // when
        Response response = Api.post(GATEWAY, "/api/cards/generate", body);
        // then
        response.then().statusCode(201).body("generated", equalTo(count)).body("cards", hasSize(count))
                .body("cards.pan", everyItem(matchesPattern("400000[0-9]{10}")));
        assertEquals(count, response.jsonPath().getList("cards.pan").stream().distinct().count());
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, 0, 10001})
    void generateInvalidCount(int count) {
        // given — configured maximum is 10000 (application.properties).
        ObjectNode body = Data.object().put("count", count);
        body.putArray("bins").add("400000");
        // when
        Response response = Api.post(GATEWAY, "/api/cards/generate", body);
        // then
        Checks.error(response, 400, "card-management").body("message", not(isEmptyOrNullString()));
    }

    @Test
    void generateRequiresBins() {
        // given
        ObjectNode body = Data.object().put("count", 1);
        body.putArray("bins");
        // when
        Response response = Api.post(GATEWAY, "/api/cards/generate", body);
        // then
        Checks.error(response, 400, "card-management")
                .body("error", equalTo("MethodArgumentNotValidException"))
                .body("message", equalTo("must not be empty"));
    }

    @Test
    void bulkUpdateOnlyTouchesOwnPans() {
        // given
        String pan = freshPan();
        String control = freshPan();
        ObjectNode body = Data.object().put("status", "BLOCKED");
        body.putArray("pans").add(pan);
        // when
        Response response = Api.post(GATEWAY, "/api/cards/bulk-update", body);
        // then
        response.then().statusCode(200).body("updated", equalTo(1));
        given().spec(CARDS).when().get("/api/cards/{pan}", pan).then().statusCode(200).body("status", equalTo("BLOCKED"));
        given().spec(CARDS).when().get("/api/cards/{pan}", control).then().statusCode(200).body("status", equalTo("ACTIVE"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void bulkSelectorsMustBeExclusive(boolean both) {
        // given
        ObjectNode body = Data.object().put("status", "BLOCKED");
        if (both) { body.putArray("bins").add("999999"); body.putArray("pans").add(Data.unknownPan()); }
        // when
        Response response = Api.post(GATEWAY, "/api/cards/bulk-update", body);
        // then
        Checks.error(response, 400, "card-management").body("message", containsString("provided"));
    }

    @ParameterizedTest
    @CsvSource({"limit,0,400", "limit,-1,400", "limit,10001,413", "offset,-1,400"})
    void listPaginationRejectsInvalidBoundaries(String field, int value, int http) {
        // given
        String unique = Data.token(8);
        // when
        Response response = given().spec(GATEWAY).queryParam(field, value).queryParam("issuerId", unique.toUpperCase())
                .when().get("/api/cards");
        // then
        Checks.error(response, http, "card-management").body("message", containsStringIgnoringCase(field));
    }

    @Test
    void cardListFiltersAndEmptyPagePreserveTotal() {
        // given
        ObjectNode card = card(10000, 1000, 5000);
        String created = card.path("createdAt").asText();
        Map<String, Object> filters = Map.of("bin", "400000", "issuerId", "ISS001", "status", "ACTIVE",
                "startDate", created, "endDate", created, "limit", 1, "offset", 0);
        // when
        Response response = given().spec(GATEWAY).queryParams(filters).when().get("/api/cards");
        // then
        response.then().statusCode(200).body("total", greaterThanOrEqualTo(1)).body("cards", hasSize(1))
                .body("cards[0].pan", equalTo(card.path("pan").asText()));
        Map<String, Object> emptyPage = new java.util.HashMap<>(filters);
        emptyPage.put("offset", 1000000);
        given().spec(GATEWAY).queryParams(emptyPage).when().get("/api/cards")
                .then().statusCode(200).body("cards", hasSize(0)).body("total", greaterThanOrEqualTo(1));
    }
}
