package com.processing.api;

import com.processing.api.support.ApiTest;
import com.processing.api.support.Data;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Map;

import static io.restassured.RestAssured.given;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.*;

class AuthorizationApiTest extends ApiTest {
    @ParameterizedTest
    @CsvSource({"BLOCKED,05,CARD_BLOCKED", "INACTIVE,05,CARD_INACTIVE", "EXPIRED,54,CARD_EXPIRED"})
    void cardStatusDeclinesWithDistinctReason(String status, String code, String reason) {
        // given — AuthServiceImpl status switch / DeclineOutcome
        var pan = (String) createCard().get("pan");
        patch(pan, Map.of("status", status));
        var body = Data.authorization(pan);
        // when
        var response = given().spec(AUTH).body(body).when().post("/api/internal/authorize");
        // then — same code 05 must not hide different blocked/inactive reasons
        response.then().statusCode(403)
                .body("stan", equalTo(body.get("stan")), "status", equalTo("DECLINED"),
                        "responseCode", equalTo(code), "declineReason", equalTo(reason),
                        "rrn", nullValue(), "authCode", nullValue(), "processingTimeMs", greaterThanOrEqualTo(0));
        balance(pan, 50000);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void cardNotFoundThroughUnknownBinOrMissingCard(boolean unknownBin) {
        // given — RoutingService and AuthServiceImpl getCard failure are separate paths
        var body = Data.authorization(unknownBin ? "999999" + Data.digits(10) : Data.missingPan());
        // when
        var response = given().spec(GATEWAY).body(body).when().post("/api/transactions");
        // then — public API returns a domain decline, not a Gateway validation error
        response.then().statusCode(200).body("stan", equalTo(body.get("stan")), "status", equalTo("DECLINED"),
                "responseCode", equalTo("14"), "declineReason", equalTo("CARD_NOT_FOUND"),
                "authCode", nullValue(), "rrn", nullValue());
    }

    @Test
    void directMissingCardReturns404WithDomainBody() {
        // given — AuthControllerImpl HTTP mapping
        var body = Data.authorization(Data.missingPan());
        // when
        var response = given().spec(AUTH).body(body).when().post("/api/internal/authorize");
        // then
        response.then().statusCode(404).body("responseCode", equalTo("14"),
                "declineReason", equalTo("CARD_NOT_FOUND"), "stan", equalTo(body.get("stan")),
                "status", equalTo("DECLINED"));
    }

    @Test
    void activeCardExpiresThroughRequestDate() {
        // given — AuthServiceImpl compares transmission date to last valid day, not wall clock
        var pan = (String) createCard().get("pan");
        var body = Data.authorization(pan);
        body.put("transmissionDateTime", LocalDate.now(ZoneOffset.UTC).plusYears(4)
                .atStartOfDay().toInstant(ZoneOffset.UTC).toString());
        // when
        var response = given().spec(AUTH).body(body).when().post("/api/internal/authorize");
        // then
        response.then().statusCode(403).body("responseCode", equalTo("54"),
                "declineReason", equalTo("CARD_EXPIRED"), "status", equalTo("DECLINED"));
        balance(pan, 50000);
    }

    @ParameterizedTest
    @ValueSource(ints = {99, 100, 101})
    void balanceBoundary(int amount) {
        // given — AuthServiceImpl amount > availableBalance, equality is allowed
        var pan = (String) createCard(1000, 2000, 100).get("pan");
        var body = Data.authorization(pan);
        body.put("amount", amount);
        // when
        var response = given().spec(AUTH).body(body).when().post("/api/internal/authorize");
        // then
        response.then().statusCode(amount > 100 ? 422 : 200)
                .body("responseCode", equalTo(amount > 100 ? "51" : "00"),
                        "status", equalTo(amount > 100 ? "DECLINED" : "APPROVED"),
                        "declineReason", amount > 100 ? equalTo("INSUFFICIENT_FUNDS") : nullValue());
        balance(pan, amount > 100 ? 100 : 100 - amount);
    }

    @ParameterizedTest
    @ValueSource(ints = {99, 100, 101})
    void dailyLimitBoundary(int amount) {
        // given — limit_usage repository permits equality, rejects one minor unit over
        var pan = (String) createCard(100, 200, 1000).get("pan");
        var body = Data.authorization(pan);
        body.put("amount", amount);
        // when
        var response = given().spec(AUTH).body(body).when().post("/api/internal/authorize");
        // then — limit declines map to 400 in AuthControllerImpl
        response.then().statusCode(amount > 100 ? 400 : 200)
                .body("responseCode", equalTo(amount > 100 ? "61" : "00"),
                        "status", equalTo(amount > 100 ? "DECLINED" : "APPROVED"),
                        "declineReason", amount > 100 ? equalTo("EXCEEDS_AMOUNT_LIMIT") : nullValue());
        balance(pan, amount > 100 ? 1000 : 1000 - amount);
    }

    @Test
    void monthlyLimitAcrossDifferentDays() {
        // given — accumulate through API, never write limit_usage directly
        var pan = (String) createCard(100, 150, 1000).get("pan");
        var today = LocalDate.now(ZoneOffset.UTC).withDayOfMonth(1);
        var first = Data.authorization(pan);
        first.put("transmissionDateTime", today.atStartOfDay().toInstant(ZoneOffset.UTC).toString());
        given().spec(AUTH).body(first).when().post("/api/internal/authorize").then().statusCode(200)
                .body("status", equalTo("APPROVED"), "responseCode", equalTo("00"));
        var second = Data.authorization(pan);
        second.put("transmissionDateTime", today.plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC).toString());
        second.put("amount", 51);
        // when
        var response = given().spec(AUTH).body(second).when().post("/api/internal/authorize");
        // then
        response.then().statusCode(400).body("responseCode", equalTo("61"),
                "declineReason", equalTo("EXCEEDS_AMOUNT_LIMIT"), "status", equalTo("DECLINED"));
        balance(pan, 900);
    }

    @Test
    void internalRouteReturnsApproval() {
        // given — docs/api-spec.md §7
        var pan = (String) createCard().get("pan");
        var body = Data.authorization(pan);
        // when
        var response = given().spec(SWITCH).body(body).when().post("/api/internal/route");
        // then
        response.then().statusCode(200).body("status", equalTo("APPROVED"), "responseCode", equalTo("00"),
                "stan", equalTo(body.get("stan")), "authCode", matchesPattern("[A-Z0-9]{6}"));
        balance(pan, 49900);
    }

    @Test
    void authorizationRollbackRestoresBalanceAndHasNoLoggerEffect() {
        // given — direct Authorization does not publish transactions to Logger
        var pan = (String) createCard().get("pan");
        var auth = given().spec(AUTH).body(Data.authorization(pan)).when().post("/api/internal/authorize")
                .then().statusCode(200).body("responseCode", equalTo("00"))
                .extract().jsonPath().getString("rrn");
        var body = Data.rollback(pan, 100, auth);
        // when
        var response = given().spec(AUTH).body(body).when().post("/api/internal/rollback");
        // then
        response.then().statusCode(200).body("responseCode", equalTo("00"), "status", equalTo("APPROVED"),
                "rrn", equalTo(auth), "declineReason", nullValue());
        await().during(ABSENCE_WINDOW).atMost(DELIVERY_TIMEOUT).pollInterval(POLL_INTERVAL).untilAsserted(() -> {
            balance(pan, 50000);
            noTransactions(pan);
        });
        given().spec(AUTH).body(body).when().post("/api/internal/rollback").then().statusCode(409)
                .body("status", equalTo("DECLINED"), "responseCode", equalTo("05"),
                        "declineReason", equalTo("ALREADY_ROLLED_BACK"), "rrn", equalTo(auth));
        balance(pan, 50000);
    }

    @Test
    void missingRollbackReturns404() {
        // given — AuthControllerImpl TRANSACTION_NOT_FOUND
        var pan = (String) createCard().get("pan");
        var body = Data.rollback(pan, 100, Data.digits(12));
        // when
        var response = given().spec(AUTH).body(body).when().post("/api/internal/rollback");
        // then
        response.then().statusCode(404).body("status", equalTo("DECLINED"), "responseCode", equalTo("14"),
                "declineReason", equalTo("TRANSACTION_NOT_FOUND"), "rrn", equalTo(body.get("rrn")));
        balance(pan, 50000);
    }
}
