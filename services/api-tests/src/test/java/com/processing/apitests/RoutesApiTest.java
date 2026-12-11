package com.processing.apitests;

import com.processing.apitests.support.Api;
import com.processing.apitests.support.Data;
import io.restassured.response.Response;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static com.processing.apitests.support.Api.*;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.*;

/** Gateway application.yml: extra public documentation routes, absent from api-spec.md. */
class RoutesApiTest {
    @ParameterizedTest
    @ValueSource(strings = {"switch", "logger", "terminal", "merchant", "cards"})
    void proxiedOpenApiDocumentHasPaths(String service) {
        // given
        String trace = Data.token(12);
        // when
        Response response = given().spec(GATEWAY).header("X-Request-ID", trace).when().get("/" + service + "-docs");
        // then
        response.then().statusCode(200).body("openapi", startsWith("3."))
                .body("info.title", not(isEmptyOrNullString())).body("paths.size()", greaterThanOrEqualTo(1));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/simulator/merchants", "/api/bins"})
    void controllerExistsButHasNoGatewayRoute(String path) {
        // given
        String trace = Data.token(12);
        // when
        Response direct = given().spec(path.endsWith("bins") ? CARDS : MERCHANT).header("X-Request-ID", trace).when().get(path);
        Response publicResponse = given().spec(GATEWAY).header("X-Request-ID", trace).when().get(path);
        // then — known routing limitation, not disguised as a working public endpoint.
        direct.then().statusCode(200).body("size()", greaterThanOrEqualTo(1));
        publicResponse.then().statusCode(404).body("path", equalTo(path)).body("status", equalTo(404));
    }
}
