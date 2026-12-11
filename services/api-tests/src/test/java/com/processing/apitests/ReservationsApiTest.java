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
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.*;

/** CardController, CardServiceImpl, Reservation.startRollback, AuthControllerImpl.rollback. */
class ReservationsApiTest {
    @Test
    void reserveThenRollbackRestoresExactlyTheInitialBalance() {
        // given
        String pan = freshPan();
        String rrn = Data.digits(12);
        Api.post(GATEWAY, "/api/cards/" + pan + "/reserve", Data.reserve(rrn, 100)).then().statusCode(200)
                .body("pan", equalTo(pan)).body("availableBalance", equalTo(9900));
        // when
        Response response = Api.post(GATEWAY, "/api/cards/" + pan + "/rollback", Data.rollback(pan, rrn, 100));
        // then
        response.then().statusCode(200).body("pan", equalTo(pan)).body("availableBalance", equalTo(10000));
        balance(pan, 10000);
    }

    @ParameterizedTest
    @ValueSource(ints = {100, 101})
    void reserveDuplicateRrnNeverDebitsAgain(int secondAmount) {
        // given — identical and conflicting redeliveries have the same CMS conflict status.
        String pan = freshPan();
        String rrn = Data.digits(12);
        Api.post(GATEWAY, "/api/cards/" + pan + "/reserve", Data.reserve(rrn, 100)).then().statusCode(200)
                .body("availableBalance", equalTo(9900));
        // when
        Response response = Api.post(GATEWAY, "/api/cards/" + pan + "/reserve", Data.reserve(rrn, secondAmount));
        // then
        Checks.error(response, 409, "card-management").body("error", equalTo("ReservationAlreadyExistsException"));
        balance(pan, 9900);
    }

    @Test
    void reserveInsufficientFundsIs402NotGenericError() {
        // given
        String pan = card(100, 1000, 10000).path("pan").asText();
        // when
        Response response = Api.post(GATEWAY, "/api/cards/" + pan + "/reserve", Data.reserve(Data.digits(12), 101));
        // then
        Checks.error(response, 402, "card-management").body("error", equalTo("InsufficientFundsException"));
        balance(pan, 100);
    }

    @Test
    void repeatedRollbackCannotCreditTwice() {
        // given
        String pan = freshPan();
        String rrn = Data.digits(12);
        Api.post(GATEWAY, "/api/cards/" + pan + "/reserve", Data.reserve(rrn, 100)).then().statusCode(200)
                .body("availableBalance", equalTo(9900));
        ObjectNode request = Data.rollback(pan, rrn, 100);
        Api.post(GATEWAY, "/api/cards/" + pan + "/rollback", request).then().statusCode(200)
                .body("availableBalance", equalTo(10000));
        // when
        Response response = Api.post(GATEWAY, "/api/cards/" + pan + "/rollback", request);
        // then
        Checks.error(response, 409, "card-management").body("error", equalTo("RollbackAlreadySatisfiedException"));
        await().during(QUIET_WINDOW).atMost(QUIET_WINDOW.plusSeconds(2)).pollInterval(POLL)
                .untilAsserted(() -> balance(pan, 10000));
    }

    @Test
    void rollbackDoesNotCreateAnAuthorizedTransactionLater() {
        // given — direct reservation/rollback, no Switch publication is requested.
        String pan = freshPan();
        String rrn = Data.digits(12);
        Api.post(GATEWAY, "/api/cards/" + pan + "/reserve", Data.reserve(rrn, 100)).then().statusCode(200)
                .body("availableBalance", equalTo(9900));
        // when
        Response response = Api.post(AUTH, "/api/internal/rollback", Data.rollback(pan, rrn, 100));
        // then — observe absence throughout the window, not just at its beginning.
        response.then().statusCode(200).body("rrn", equalTo(rrn)).body("status", equalTo("APPROVED"))
                .body("responseCode", equalTo("00")).body("declineReason", nullValue());
        balance(pan, 10000);
        noTransactionDuringWindow(pan);
    }

    @Test
    void unknownReservationHasRollbackDomainReason() {
        // given
        String pan = freshPan();
        ObjectNode request = Data.rollback(pan, Data.digits(12), 100);
        // when
        Response response = Api.post(AUTH, "/api/internal/rollback", request);
        // then
        response.then().statusCode(404).body("status", equalTo("DECLINED"))
                .body("responseCode", equalTo("14")).body("declineReason", equalTo("TRANSACTION_NOT_FOUND"));
        balance(pan, 10000);
    }

    @Test
    void authorizationRollbackRepeatHas409AndReason() {
        // given
        String pan = freshPan();
        String rrn = Data.digits(12);
        Api.post(GATEWAY, "/api/cards/" + pan + "/reserve", Data.reserve(rrn, 100)).then().statusCode(200)
                .body("availableBalance", equalTo(9900));
        ObjectNode request = Data.rollback(pan, rrn, 100);
        Api.post(AUTH, "/api/internal/rollback", request).then().statusCode(200).body("status", equalTo("APPROVED"));
        // when
        Response response = Api.post(AUTH, "/api/internal/rollback", request);
        // then
        response.then().statusCode(409).body("responseCode", equalTo("05"))
                .body("declineReason", equalTo("ALREADY_ROLLED_BACK")).body("status", equalTo("DECLINED"));
        balance(pan, 10000);
    }

    @ParameterizedTest
    @CsvSource({"amount,0", "amount,-1", "rrn,12345678901", "rrn,1234567890123", "rrn,ABCDEFGHIJKL"})
    void reserveValidation(String field, String value) {
        // given
        String pan = freshPan();
        ObjectNode request = Data.reserve(Data.digits(12), 100);
        if (field.equals("amount")) { request.put(field, Integer.parseInt(value)); }
        else { request.put(field, value); }
        // when
        Response response = Api.post(GATEWAY, "/api/cards/" + pan + "/reserve", request);
        // then
        Checks.error(response, 400, "card-management")
                .body("error", equalTo("MethodArgumentNotValidException"))
                .body("message", equalTo(field.equals("amount")
                        ? "must be greater than 0" : "RRN number must contain exactly 12 digits"));
        balance(pan, 10000);
    }
}
