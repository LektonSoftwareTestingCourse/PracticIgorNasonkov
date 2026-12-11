package com.processing.apitests;

import com.processing.apitests.support.Data;
import io.restassured.response.Response;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static com.processing.apitests.support.Api.*;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.*;

/** Internal HTTP dependency used by Authorization: BinLookupController. Not routed by Gateway. */
class BinLookupApiTest {
    @ParameterizedTest
    @CsvSource({"400000,ISS001", "400001,ISS002", "400002,ISS003", "400003,ISS004", "400004,ISS005"})
    void everyKnownBinResolvesIssuer(String bin, String issuer) {
        // given
        String trace = Data.token(12);
        // when
        Response response = given().spec(BIN).header("X-Request-ID", trace).queryParam("delay", 0)
                .queryParam("fail", false).when().get("/api/bin/{bin}", bin);
        // then
        response.then().statusCode(200).body("bin", equalTo(bin)).body("issuerId", equalTo(issuer))
                .body("issuerName", not(isEmptyOrNullString()));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void unknownAndArtificialFailureHaveDeliberatelyEmptyBodies(boolean fail) {
        // given
        String bin = "9" + Data.digits(5);
        // when
        Response response = given().spec(BIN).queryParam("fail", fail).when().get("/api/bin/{bin}", bin);
        // then — BinLookupController explicitly uses build(), not ErrorResponse.
        response.then().statusCode(fail ? 500 : 404).body(isEmptyString());
    }
}
