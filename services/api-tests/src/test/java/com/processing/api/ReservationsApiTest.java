package com.processing.api;

import com.processing.api.support.ApiTest;
import com.processing.api.support.Data;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Map;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.*;

class ReservationsApiTest extends ApiTest {
    @Test
    void reserveAndRollbackDuplicateDeliveryDoesNotRepeatMoneyMovement() {
        // given — CardServiceImpl reserve key=(rrn,pan); duplicates conflict rather than return success
        var pan = (String) createCard().get("pan");
        var rrn = Data.digits(12);
        var reserve = Data.reserve(100, rrn);
        // when
        var response = given().spec(GATEWAY).body(reserve).when().post("/api/cards/{pan}/reserve", pan);
        // then
        response.then().statusCode(200).body("pan", equalTo(pan), "availableBalance", equalTo(49900));
        given().spec(GATEWAY).body(reserve).when().post("/api/cards/{pan}/reserve", pan).then().statusCode(409)
                .body("error", equalTo("ReservationAlreadyExistsException"), "serviceName", equalTo("card-management"));
        given().spec(GATEWAY).body(Data.reserve(101, rrn)).when().post("/api/cards/{pan}/reserve", pan)
                .then().statusCode(409).body("error", equalTo("ReservationAlreadyExistsException"),
                        "serviceName", equalTo("card-management"));
        balance(pan, 49900);
        var rollback = Data.rollback(pan, 100, rrn);
        given().spec(GATEWAY).body(rollback).when().post("/api/cards/{pan}/rollback", pan).then().statusCode(200)
                .body("pan", equalTo(pan), "availableBalance", equalTo(50000));
        given().spec(GATEWAY).body(rollback).when().post("/api/cards/{pan}/rollback", pan).then().statusCode(409)
                .body("serviceName", equalTo("card-management"), "error", equalTo("RollbackAlreadySatisfiedException"));
        balance(pan, 50000);
    }

    @ParameterizedTest
    @ValueSource(strings = {"reserve", "rollback"})
    void unknownCard(String operation) {
        // given — CardServiceImpl getCardForUpdate
        var pan = Data.missingPan();
        var body = Data.rollback(pan, 100, Data.digits(12));
        // when
        var response = given().spec(GATEWAY).body(body).when().post("/api/cards/{pan}/" + operation, pan);
        // then
        response.then().statusCode(404).body("serviceName", equalTo("card-management"),
                "error", equalTo("CardNotFoundException"), "message", containsString(pan.substring(12)));
    }

    @Test
    void missingReservation() {
        // given — ReservationNotFoundException
        var pan = (String) createCard().get("pan");
        var rrn = Data.digits(12);
        // when
        var response = given().spec(GATEWAY).body(Data.rollback(pan, 100, rrn))
                .when().post("/api/cards/{pan}/rollback", pan);
        // then
        response.then().statusCode(404).body("serviceName", equalTo("card-management"),
                "error", equalTo("ReservationNotFoundException"), "message", containsString(rrn));
        balance(pan, 50000);
    }

    @Test
    void reserveInsufficientFunds() {
        // given — Card.startReservation
        var pan = (String) createCard(100, 200, 50).get("pan");
        // when
        var response = given().spec(GATEWAY).body(Data.reserve(51, Data.digits(12)))
                .when().post("/api/cards/{pan}/reserve", pan);
        // then
        response.then().statusCode(402).body("serviceName", equalTo("card-management"),
                "error", equalTo("InsufficientFundsException"), "message", not(isEmptyOrNullString()));
        balance(pan, 50);
    }

    @ParameterizedTest
    @ValueSource(strings = {"BLOCKED", "EXPIRED", "INACTIVE"})
    void reserveNonActiveCard(String status) {
        // given — Card.checkStatusOrThrow
        var pan = (String) createCard().get("pan");
        patch(pan, Map.of("status", status));
        // when
        var response = given().spec(GATEWAY).body(Data.reserve(100, Data.digits(12)))
                .when().post("/api/cards/{pan}/reserve", pan);
        // then
        response.then().statusCode(409).body("serviceName", equalTo("card-management"),
                "error", equalTo("IllegalStateException"), "message", containsString(status));
        balance(pan, 50000);
    }

    @ParameterizedTest
    @CsvSource({"reserve,0", "reserve,-1", "rollback,0", "rollback,-1"})
    void nonPositiveMoney(String operation, int amount) {
        // given — ReserveRequest / RollbackRequest @Positive
        var pan = (String) createCard().get("pan");
        var body = Data.rollback(pan, amount, Data.digits(12));
        // when
        var response = given().spec(GATEWAY).body(body).when().post("/api/cards/{pan}/" + operation, pan);
        // then
        response.then().statusCode(400).body("serviceName", equalTo("card-management"),
                "error", equalTo("MethodArgumentNotValidException"), "message", containsString("amount"));
        balance(pan, 50000);
    }

    @ParameterizedTest
    @CsvSource({"reserve,12345678901", "reserve,1234567890123", "reserve,ABCDEFGHIJKL",
            "rollback,12345678901", "rollback,1234567890123", "rollback,ABCDEFGHIJKL"})
    void invalidRrnDoesNotMoveMoney(String operation, String rrn) {
        // given — ReserveRequest/RollbackRequest @Rrn: exactly 12 digits
        var pan = (String) createCard().get("pan");
        var body = Data.rollback(pan, 100, rrn);
        // when
        var response = given().spec(GATEWAY).body(body).when().post("/api/cards/{pan}/" + operation, pan);
        // then
        response.then().statusCode(400).body("serviceName", equalTo("card-management"),
                "error", equalTo("MethodArgumentNotValidException"), "message", containsString("12 digits"));
        balance(pan, 50000);
    }

    @ParameterizedTest
    @ValueSource(strings = {"reserve", "rollback"})
    void missingRrnDoesNotMoveMoney(String operation) {
        // given — @NotBlank; amount remains valid
        var pan = (String) createCard().get("pan");
        var body = Map.of("pan", pan, "amount", 100);
        // when
        var response = given().spec(GATEWAY).body(body).when().post("/api/cards/{pan}/" + operation, pan);
        // then
        response.then().statusCode(400).body("serviceName", equalTo("card-management"),
                "error", equalTo("MethodArgumentNotValidException"), "message", containsString("rrn"));
        balance(pan, 50000);
    }

    @ParameterizedTest
    @ValueSource(strings = {"reserve", "rollback"})
    void missingAmountIsRejected(String operation) {
        // given — amount @NotNull, valid PAN/RRN
        var pan = (String) createCard().get("pan");
        var body = Map.of("pan", pan, "rrn", Data.digits(12));
        // when
        var response = given().spec(GATEWAY).body(body).when().post("/api/cards/{pan}/" + operation, pan);
        // then
        response.then().statusCode(400).body("serviceName", equalTo("card-management"),
                "error", equalTo("MethodArgumentNotValidException"), "message", containsString("amount"));
        balance(pan, 50000);
    }
}
