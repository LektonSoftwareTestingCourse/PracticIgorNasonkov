package com.processing.api;

import com.processing.api.support.ApiTest;
import com.processing.api.support.Data;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.*;

class BinMappingsApiTest extends ApiTest {
    @Test
    void mappingCrudAndDuplicateConflict() {
        // given — CMS controller endpoint is NOT exposed by Gateway routes; don't change seeded BINs
        var bin = "8" + Data.digits(5);
        var body = Map.of("bin", bin, "issuerId", "API" + Data.digits(6));
        // when
        var response = given().spec(CARDS).body(body).when().post("/api/bins");
        // then
        response.then().statusCode(201).body("bin", equalTo(bin), "issuerId", equalTo(body.get("issuerId")));
        try {
            given().spec(CARDS).when().get("/api/bins/{bin}", bin).then().statusCode(200)
                    .body("bin", equalTo(bin), "issuerId", equalTo(body.get("issuerId")));
            given().spec(CARDS).when().get("/api/bins").then().statusCode(200)
                    .body("findAll { it.bin == '" + bin + "' }.issuerId", contains(body.get("issuerId")));
            given().spec(CARDS).body(body).when().post("/api/bins").then().statusCode(409)
                    .body("serviceName", equalTo("card-management"), "error", equalTo("BinAlreadyExistException"),
                            "message", containsString(bin));
        } finally {
            given().spec(CARDS).when().delete("/api/bins/{bin}", bin).then().statusCode(204).body(isEmptyString());
        }
        given().spec(CARDS).when().get("/api/bins/{bin}", bin).then().statusCode(404)
                .body("serviceName", equalTo("card-management"), "error", equalTo("BinNotFoundException"),
                        "message", containsString(bin));
        given().spec(CARDS).when().delete("/api/bins/{bin}", bin).then().statusCode(404)
                .body("serviceName", equalTo("card-management"), "error", equalTo("BinNotFoundException"));
    }

    @Test
    void invalidMappingBin() {
        // given — CreateBinIssuerRequest @Bin
        var body = Map.of("bin", "12345", "issuerId", "API123");
        // when
        var response = given().spec(CARDS).body(body).when().post("/api/bins");
        // then
        response.then().statusCode(400).body("serviceName", equalTo("card-management"),
                "error", equalTo("MethodArgumentNotValidException"), "message", not(isEmptyOrNullString()));
    }
}
