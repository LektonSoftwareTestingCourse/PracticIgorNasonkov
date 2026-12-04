package com.processing.api;

import com.processing.api.support.ApiTest;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.*;

class BinLookupApiTest extends ApiTest {
    @ParameterizedTest
    @CsvSource({"400000,ISS001", "400001,ISS002", "400002,ISS003", "400003,ISS004", "400004,ISS005"})
    void knownBin(String bin, String issuer) {
        // given — BinLookupController static synthetic table; delay=1 covers optional delay parameter
        var request = given().spec(BIN).queryParam("delay", 1).queryParam("fail", false);
        // when
        var response = request.when().get("/api/bin/{bin}", bin);
        // then
        response.then().statusCode(200).body("bin", equalTo(bin), "issuerId", equalTo(issuer),
                "issuerName", not(isEmptyOrNullString()));
    }

    @ParameterizedTest
    @CsvSource({"999999,false,404", "400000,true,500"})
    void lookupFailuresHaveDocumentedEmptyBody(String bin, boolean fail, int status) {
        // given — BinLookupController explicitly returns build() for 404/500
        var request = given().spec(BIN).queryParam("fail", fail);
        // when
        var response = request.when().get("/api/bin/{bin}", bin);
        // then
        response.then().statusCode(status).body(isEmptyString());
    }
}
