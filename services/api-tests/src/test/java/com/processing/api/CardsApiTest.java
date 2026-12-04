package com.processing.api;

import com.processing.api.support.ApiTest;
import com.processing.api.support.Data;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Map;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.*;

class CardsApiTest extends ApiTest {
    @Test
    void createReadPatchAndSoftDelete() {
        // given — CardController CRUD and Card.deleted
        var card = createCard();
        var pan = (String) card.get("pan");
        given().spec(GATEWAY).when().get("/api/cards/{pan}", pan).then().statusCode(200)
                .body("id", equalTo(card.get("id")), "cardholderName", equalTo(card.get("cardholderName")),
                        "issuerId", equalTo("ISS001"), "createdAt", notNullValue());
        // when
        var patched = given().spec(GATEWAY).body(Map.of("status", "BLOCKED", "availableBalance", 123))
                .when().patch("/api/cards/{pan}", pan);
        // then
        patched.then().statusCode(200).body("status", equalTo("BLOCKED"), "availableBalance", equalTo(123),
                "dailyLimit", equalTo(10000), "pan", equalTo(pan));
        given().spec(GATEWAY).when().delete("/api/cards/{pan}", pan).then().statusCode(204).body(isEmptyString());
        given().spec(CARDS).when().get("/api/cards/{pan}", pan).then().statusCode(404)
                .body("error", equalTo("CardNotFoundException"), "serviceName", equalTo("card-management"));
        given().spec(GATEWAY).when().delete("/api/cards/{pan}", pan).then().statusCode(404)
                .body("serviceName", equalTo("card-management"), "error", equalTo("CardNotFoundException"));
    }

    @Test
    void cacheMissThenHitAndPatchInvalidation() {
        // given — ResponseCachingGatewayFilterFactory (unique URL, sequential suite)
        var pan = (String) createCard().get("pan");
        given().spec(GATEWAY).when().get("/api/cards/{pan}", pan).then().statusCode(200)
                .header("X-Cache", equalTo("MISS")).body("pan", equalTo(pan), "status", equalTo("ACTIVE"));
        // when
        var cached = given().spec(GATEWAY).when().get("/api/cards/{pan}", pan);
        // then
        cached.then().statusCode(200).header("X-Cache", equalTo("HIT"))
                .body("pan", equalTo(pan), "status", equalTo("ACTIVE"));
        patch(pan, Map.of("status", "BLOCKED"));
        given().spec(GATEWAY).when().get("/api/cards/{pan}", pan).then().statusCode(200)
                .header("X-Cache", oneOf("MISS", "HIT")).body("pan", equalTo(pan), "status", equalTo("BLOCKED"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"get", "patch", "delete"})
    void unknownPanReturnsCardError(String method) {
        // given — CardController / CardNotFoundException
        var pan = Data.missingPan();
        var request = given().spec(GATEWAY);
        if (method.equals("patch")) {
            request.body(Map.of("status", "BLOCKED"));
        }
        // when
        var response = request.when().request(method, "/api/cards/" + pan);
        // then
        response.then().statusCode(404).body("serviceName", equalTo("card-management"),
                "error", equalTo("CardNotFoundException"), "message", containsString(pan.substring(12)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"123456789012345", "12345678901234567", "AAAAAAAAAAAAAAAA"})
    void invalidPanHas400(String pan) {
        // given — @Pan, exactly 16 digits
        var request = given().spec(GATEWAY);
        // when
        var response = request.when().get("/api/cards/{pan}", pan);
        // then
        response.then().statusCode(400).body("serviceName", equalTo("card-management"),
                "error", equalTo("ConstraintViolationException"), "message", containsString("pan"));
    }

    @ParameterizedTest
    @CsvSource({"bin,40000", "bin,4000000", "bin,ABCDEF", "cardholderName,ivan",
            "currencyCode,64", "currencyCode,6430", "currencyCode,ABC"})
    void invalidCreateClass(String field, String value) {
        // given — CreateCardRequest annotations; field and rule identify the invalid class
        var body = Data.card(100, 200, 1000);
        body.put(field, value);
        // when
        var response = given().spec(GATEWAY).body(body).when().post("/api/cards");
        // then
        response.then().statusCode(400).body("serviceName", equalTo("card-management"),
                "error", equalTo("MethodArgumentNotValidException"), "message", containsString(field + ":"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"dailyLimit", "monthlyLimit"})
    void negativeLimit(String field) {
        // given — @NotNegative
        var body = Data.card(100, 200, 1000);
        body.put(field, -1);
        // when
        var response = given().spec(GATEWAY).body(body).when().post("/api/cards");
        // then
        response.then().statusCode(400).body("serviceName", equalTo("card-management"),
                "error", equalTo("MethodArgumentNotValidException"), "message", containsString(field + ":"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"bin", "cardholderName", "currencyCode"})
    void missingRequiredCreateField(String field) {
        // given — CreateCardRequest @NotBlank, exactly one missing field
        var body = Data.card(100, 200, 1000);
        body.remove(field);
        // when
        var response = given().spec(GATEWAY).body(body).when().post("/api/cards");
        // then
        response.then().statusCode(400).body("serviceName", equalTo("card-management"),
                "error", equalTo("MethodArgumentNotValidException"), "message", containsString(field + ":"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"dailyLimit", "monthlyLimit"})
    void patchNegativeLimitDoesNotChangeMoney(String field) {
        // given — PatchCardRequest @NotNegative
        var pan = (String) createCard().get("pan");
        var body = Map.of(field, -1);
        // when
        var response = given().spec(GATEWAY).body(body).when().patch("/api/cards/{pan}", pan);
        // then
        response.then().statusCode(400).body("serviceName", equalTo("card-management"),
                "error", equalTo("MethodArgumentNotValidException"), "message", containsString(field + ":"));
        balance(pan, 50000);
    }

    @Test
    void zeroLimitsAreValidBoundary() {
        // given — @NotNegative permits zero rather than requiring positivity
        var body = Data.card(0, 0, 0);
        // when
        var response = given().spec(GATEWAY).body(body).when().post("/api/cards");
        // then
        response.then().statusCode(201).body("pan", matchesPattern("400000\\d{10}"), "status", equalTo("ACTIVE"),
                "dailyLimit", equalTo(0), "monthlyLimit", equalTo(0), "availableBalance", equalTo(0));
    }

    @Test
    void unknownBinCannotCreateCard() {
        // given — CardService.createCard must resolve a known BIN
        var body = Data.card(100, 200, 1000);
        body.put("bin", "999999");
        // when
        var response = given().spec(GATEWAY).body(body).when().post("/api/cards");
        // then
        response.then().statusCode(404).body("serviceName", equalTo("card-management"),
                "error", equalTo("BinNotFoundException"), "message", containsString("999999"));
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2})
    void generateExactCount(int count) {
        // given — docs/api-spec.md §2
        var body = Map.of("count", count, "bins", List.of("400001", "400002"));
        // when
        var response = given().spec(GATEWAY).body(body).when().post("/api/cards/generate");
        // then
        response.then().statusCode(201).body("generated", equalTo(count), "cards", hasSize(count),
                "cards.pan", everyItem(matchesPattern("\\d{16}")),
                "cards.status", everyItem(oneOf("ACTIVE", "INACTIVE", "BLOCKED")), "cards.bin", everyItem(oneOf("400001", "400002")));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1, 10001})
    void invalidGenerationCount(int count) {
        // given — GenerateCardsRequest @Min(1), configured generator max 10000
        var body = Map.of("count", count, "bins", List.of("400000"));
        // when
        var response = given().spec(GATEWAY).body(body).when().post("/api/cards/generate");
        // then
        response.then().statusCode(400).body("serviceName", equalTo("card-management"),
                "error", not(isEmptyOrNullString()), "message", not(isEmptyOrNullString()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"empty", "short", "unknown"})
    void invalidGenerationBins(String kind) {
        // given — GenerateCardsRequest @NotEmpty/@Bin and issuer mapping lookup
        var bins = kind.equals("empty") ? List.<String>of()
                : List.of(kind.equals("short") ? "40000" : "999999");
        var body = Map.of("count", 1, "bins", bins);
        // when
        var response = given().spec(GATEWAY).body(body).when().post("/api/cards/generate");
        // then
        response.then().statusCode(kind.equals("unknown") ? 404 : 400)
                .body("serviceName", equalTo("card-management"), "error", not(isEmptyOrNullString()),
                        "message", not(isEmptyOrNullString()));
    }

    @Test
    void listFiltersSelectOwnedCard() {
        // given — CardController all query filters; exact createdAt bounds isolate own card
        var card = createCard();
        var pan = (String) card.get("pan");
        var created = java.time.Instant.parse((String) card.get("createdAt"));
        // when
        var response = given().spec(GATEWAY).queryParams(Map.of("status", "ACTIVE", "bin", "400000",
                "issuerId", "ISS001", "startDate", created.minusMillis(1).toString(),
                "endDate", created.plusMillis(1).toString(), "limit", 100, "offset", 0))
                .when().get("/api/cards");
        // then
        response.then().statusCode(200).body("total", greaterThanOrEqualTo(1),
                "cards.findAll { it.pan == '" + pan + "' }.id", contains(card.get("id")),
                "cards.status", everyItem(equalTo("ACTIVE")), "cards.bin", everyItem(equalTo("400000")));
    }

    @ParameterizedTest
    @CsvSource({"limit,0,400", "limit,-1,400", "limit,10001,413", "offset,-1,400",
            "bin,40000,400", "issuerId,lowercase,400"})
    void invalidListParameter(String parameter, String value, int status) {
        // given — CardController annotations / TooLargeLimitException
        var request = given().spec(GATEWAY).queryParam(parameter, value);
        // when
        var response = request.when().get("/api/cards");
        // then — strict 400 exposes generic handler incorrectly returning 500 for conversion errors
        response.then().statusCode(status).body("serviceName", equalTo("card-management"),
                "message", not(isEmptyOrNullString()), "error", not(isEmptyOrNullString()));
    }

    @Test
    void bulkUpdateOwnedPanAndRejectAmbiguousSelection() {
        // given — CardServiceImpl requires exactly one of bins/pans
        var pan = (String) createCard().get("pan");
        var body = Map.of("pans", List.of(pan), "status", "BLOCKED");
        // when
        var response = given().spec(GATEWAY).body(body).when().post("/api/cards/bulk-update");
        // then
        response.then().statusCode(200).body("updated", equalTo(1));
        given().spec(CARDS).when().get("/api/cards/{pan}", pan).then().statusCode(200)
                .body("status", equalTo("BLOCKED"), "pan", equalTo(pan));
        given().spec(GATEWAY).body(Map.of("status", "ACTIVE")).when().post("/api/cards/bulk-update")
                .then().statusCode(400).body("serviceName", equalTo("card-management"),
                        "message", equalTo("Either bin or pans must be provided"));
        given().spec(GATEWAY).body(Map.of("status", "ACTIVE", "pans", List.of(pan), "bins", List.of("400000")))
                .when().post("/api/cards/bulk-update").then().statusCode(400)
                .body("serviceName", equalTo("card-management"), "message", equalTo("Only one of bin or pans must be provided"));
    }
}
