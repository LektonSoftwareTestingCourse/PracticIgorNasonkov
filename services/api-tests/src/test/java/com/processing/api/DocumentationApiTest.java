package com.processing.api;

import com.processing.api.support.ApiTest;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.*;

class DocumentationApiTest extends ApiTest {
    @ParameterizedTest
    @ValueSource(strings = {"switch", "logger", "terminal", "merchant", "cards"})
    void gatewayExposesDownstreamOpenApi(String service) {
        // given — five explicit *-docs routes in Gateway application.yml
        var request = given().spec(GATEWAY);
        // when
        var response = request.when().get("/" + service + "-docs");
        // then
        response.then().statusCode(200).body("openapi", startsWith("3."), "paths.size()", greaterThan(0),
                "info.title", not(isEmptyOrNullString()));
    }
}
