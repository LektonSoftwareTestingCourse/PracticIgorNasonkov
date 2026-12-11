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

import java.time.YearMonth;
import java.time.ZoneOffset;

import static com.processing.apitests.support.Api.*;

/** Regression expectations: current DeclineOutcome, AuthServiceImpl and Switch response factories. */
class AuthorizationApiTest {
    @ParameterizedTest
    @ValueSource(strings = {"gateway", "switch", "authorization"})
    void approvalThroughEachHttpEntryPoint(String entry) {
        // given
        String pan = freshPan();
        ObjectNode request = Data.internalAuthorization(pan);
        // when
        Response response = switch (entry) {
            case "gateway" -> Api.post(GATEWAY, "/api/transactions", request);
            case "switch" -> Api.post(SWITCH, "/api/internal/route", request);
            default -> Api.post(AUTH, "/api/internal/authorize", request);
        };
        // then
        Checks.approved(response, request.path("stan").asText());
        balance(pan, 9900);
        if (!entry.equals("authorization")) { eventuallyStored(pan, request.path("stan").asText()); }
    }

    @ParameterizedTest
    @CsvSource({"BLOCKED,05,CARD_BLOCKED", "INACTIVE,05,CARD_INACTIVE", "EXPIRED,54,CARD_EXPIRED"})
    void cardStateDeclinesHaveDistinctReason(String status, String code, String reason) {
        // given
        String pan = freshPan();
        patch(pan, Data.object().put("status", status));
        ObjectNode request = Data.internalAuthorization(pan);
        // when
        Response response = Api.post(AUTH, "/api/internal/authorize", request);
        // then
        balance(pan, 10000);
        Checks.declined(response, 403, request.path("stan").asText(), code, reason, "0100");
    }

    @Test
    void expiryReachedThroughRequestDateWithActiveCard() {
        // given — second path to CARD_EXPIRED, unlike EXPIRED card status.
        String pan = freshPan();
        ObjectNode request = Data.internalAuthorization(pan).put("transmissionDateTime",
                YearMonth.now().plusYears(4).atDay(1).atStartOfDay().toInstant(ZoneOffset.UTC).toString());
        // when
        Response response = Api.post(AUTH, "/api/internal/authorize", request);
        // then
        balance(pan, 10000);
        Checks.declined(response, 403, request.path("stan").asText(), "54", "CARD_EXPIRED", "0100");
    }

    @ParameterizedTest
    @CsvSource({"99,APPROVED", "100,APPROVED", "101,DECLINED"})
    void fundsBoundary(int amount, String status) {
        // given
        String pan = card(100, 10000, 100000).path("pan").asText();
        ObjectNode request = Data.internalAuthorization(pan).put("amount", amount);
        // when
        Response response = Api.post(AUTH, "/api/internal/authorize", request);
        // then
        balance(pan, status.equals("APPROVED") ? 100 - amount : 100);
        if (status.equals("APPROVED")) { Checks.approved(response, request.path("stan").asText()); }
        else { Checks.declined(response, 422, request.path("stan").asText(), "51", "INSUFFICIENT_FUNDS", "0100"); }
    }

    @ParameterizedTest
    @CsvSource({"daily,99", "daily,100", "daily,101", "monthly,99", "monthly,100", "monthly,101"})
    void dailyAndMonthlyLimitBoundaries(String limit, int amount) {
        // given — balance cannot mask a limit failure, the other limit is deliberately higher.
        String pan = card(10000, limit.equals("daily") ? 100 : 10000,
                limit.equals("monthly") ? 100 : 100000).path("pan").asText();
        ObjectNode request = Data.internalAuthorization(pan).put("amount", amount);
        // when
        Response response = Api.post(AUTH, "/api/internal/authorize", request);
        // then — controller currently maps EXCEEDS_AMOUNT_LIMIT to HTTP 400.
        balance(pan, amount <= 100 ? 10000 - amount : 10000);
        if (amount <= 100) { Checks.approved(response, request.path("stan").asText()); }
        else { Checks.declined(response, 400, request.path("stan").asText(), "61", "EXCEEDS_AMOUNT_LIMIT", "0100"); }
    }

    @Test
    void accumulatedDailyUsageRejectsSecondDebit() {
        // given — each request fits separately, their sum does not.
        String pan = card(10000, 150, 100000).path("pan").asText();
        ObjectNode first = Data.internalAuthorization(pan);
        Api.post(AUTH, "/api/internal/authorize", first).then().statusCode(200)
                .body("status", org.hamcrest.Matchers.equalTo("APPROVED"))
                .body("responseCode", org.hamcrest.Matchers.equalTo("00"));
        ObjectNode second = Data.internalAuthorization(pan);
        // when
        Response response = Api.post(AUTH, "/api/internal/authorize", second);
        // then
        balance(pan, 9900);
        Checks.declined(response, 400, second.path("stan").asText(), "61", "EXCEEDS_AMOUNT_LIMIT", "0100");
    }

    @ParameterizedTest
    @ValueSource(strings = {"unknown-card", "unknown-bin"})
    void missingCardAndUnroutableBinAreDifferentPaths(String path) {
        // given — 400000 is routable but no card exists; 999999 is not routable at all.
        String pan = (path.equals("unknown-card") ? "400000" : "999999") + Data.digits(10);
        ObjectNode request = Data.authorization(pan);
        // when
        Response response = Api.post(GATEWAY, "/api/transactions", request);
        // then
        Checks.declined(response, 200, request.path("stan").asText(), "14", "CARD_NOT_FOUND",
                path.equals("unknown-card") ? "0100" : "0110");
        eventuallyStored(pan, request.path("stan").asText());
    }
}
