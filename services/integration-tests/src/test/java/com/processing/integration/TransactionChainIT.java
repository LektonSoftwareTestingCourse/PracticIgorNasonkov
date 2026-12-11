package com.processing.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.github.tomakehurst.wiremock.WireMockServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.web.client.RestClient;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.RabbitMQContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/** Checks committed internal effects, not just the HTTP contract tested in practice 5. */
@Testcontainers
class TransactionChainIT {
    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");
    @Container
    static RabbitMQContainer rabbit = new RabbitMQContainer("rabbitmq:3.13-management");

    static final List<ServiceProcess> services = new ArrayList<>();
    static final WireMockServer external = new WireMockServer(wireMockConfig().dynamicPort());
    static final RestClient http = RestClient.create();
    static CachingConnectionFactory rabbitConnection;
    static ServiceProcess cards;
    static ServiceProcess router;
    static JdbcTemplate cardDb;
    static JdbcTemplate authDb;
    static JdbcTemplate loggerDb;

    @BeforeAll
    static void startChain() throws Exception {
        JdbcTemplate admin = database("public");
        for (String schema : List.of("cards", "auth", "logger")) {
            admin.execute("CREATE SCHEMA " + schema);
        }
        cardDb = database("cards");
        authDb = database("auth");
        loggerDb = database("logger");
        external.start();

        rabbitConnection = new CachingConnectionFactory(rabbit.getHost(), rabbit.getAmqpPort());
        rabbitConnection.setUsername(rabbit.getAdminUsername());
        rabbitConnection.setPassword(rabbit.getAdminPassword());

        cards = start("card-management", properties("cards"));
        cards.awaitReady();
        Map<String, String> authProperties = properties("auth");
        authProperties.put("card-management.url", cards.url());
        authProperties.put("services-to-health-check", cards.url());
        authProperties.put("bin-lookup.url", external.baseUrl());
        ServiceProcess auth = start("authorization", authProperties);
        auth.awaitReady();
        ServiceProcess logger = start("transaction-logger", properties("logger"));
        logger.awaitReady();
        Map<String, String> switchProperties = properties(null);
        switchProperties.put("switch.authorization-url", auth.url());
        switchProperties.put("switch.logger-url", logger.url());
        switchProperties.put("switch.merchant-acquirer-url", external.baseUrl());
        router = start("switch", switchProperties);
        router.awaitReady();
    }

    @BeforeEach
    void isolate() {
        cardDb.execute("TRUNCATE cards, reservations, reservation_rollbacks, outbox_event RESTART IDENTITY CASCADE");
        authDb.execute("TRUNCATE limit_usage RESTART IDENTITY CASCADE");
        loggerDb.execute("TRUNCATE transactions RESTART IDENTITY CASCADE");
        RabbitAdmin admin = new RabbitAdmin(rabbitConnection);
        admin.purgeQueue("transaction-log");
        admin.purgeQueue("transaction-log-dlq");
        external.resetAll();
        external.stubFor(get(urlEqualTo("/api/bin/400000"))
                .willReturn(okJson("{\"bin\":\"400000\",\"issuerId\":\"ISS001\"}")));
        external.stubFor(post(urlEqualTo("/api/simulator/merchant/fee"))
                .willReturn(okJson("{\"acquirerFee\":2}")));
    }

    @Test
    void approvedTransactionCommitsLimitReservationAndAsyncLog() {
        // Arrange via the real Card Management API; its generator supplies a fresh valid PAN.
        JsonNode card = http.post().uri(cards.url() + "/api/cards")
                .body(Map.of("bin", "400000", "cardholderName", "INTEGRATION TEST", "currencyCode", "643",
                        "dailyLimit", 1000, "monthlyLimit", 10000, "initialBalance", 5000))
                .retrieve().body(JsonNode.class);
        assertThat(card).isNotNull();
        String pan = card.path("pan").asText();
        http.patch().uri(cards.url() + "/api/cards/" + pan).body(Map.of("status", "ACTIVE"))
                .retrieve().toBodilessEntity();
        String stan = String.format("%06d", UUID.randomUUID().getMostSignificantBits() & 0x7fffffffL);
        stan = stan.substring(stan.length() - 6);
        Instant transmission = Instant.now();
        Map<String, Object> request = new HashMap<>();
        request.putAll(Map.of("mti", "0200", "stan", stan, "pan", pan, "processingCode", "000000",
                "amount", 100, "currencyCode", "643", "transmissionDateTime", transmission.toString(),
                "terminalId", "TERM0001", "terminalType", "POS", "merchantId", "MERCH0000000001"));
        request.put("mcc", "5411");
        request.put("acquirerId", "ACQ001");

        // This repository exposes /route on Switch; /authorize belongs to Authorization.
        JsonNode response = http.post().uri(router.url() + "/api/internal/route").body(request)
                .retrieve().body(JsonNode.class);
        assertThat(response).isNotNull();
        assertThat(response.path("status").asText()).isEqualTo("APPROVED");
        assertThat(response.path("responseCode").asText()).isEqualTo("00");
        assertThat(response.path("stan").asText()).isEqualTo(stan);
        // RRN is generated by Authorization, not supplied by the incoming request DTO.
        String rrn = response.path("rrn").asText();
        assertThat(rrn).matches("\\d{12}");

        var usage = authDb.queryForMap("SELECT daily_amount, monthly_amount FROM limit_usage"
                + " WHERE pan = ? AND usage_date = ?", pan, LocalDate.ofInstant(transmission, ZoneOffset.UTC));
        assertThat((BigDecimal) usage.get("daily_amount")).isEqualByComparingTo("100");
        assertThat((BigDecimal) usage.get("monthly_amount")).isEqualByComparingTo("100");
        var reservation = cardDb.queryForMap("SELECT reservation_amount, status FROM reservations"
                + " WHERE pan = ? AND rrn = ?", pan, rrn);
        assertThat((BigDecimal) reservation.get("reservation_amount")).isEqualByComparingTo("100");
        assertThat(reservation.get("status")).isEqualTo("RESERVED");
        assertThat(cardDb.queryForObject("SELECT available_balance FROM cards WHERE pan = ?",
                BigDecimal.class, pan)).isEqualByComparingTo("4900");

        String expectedStan = stan;
        await().atMost(5, SECONDS).pollInterval(100, MILLISECONDS).untilAsserted(() -> {
            var rows = loggerDb.queryForList("SELECT pan, stan, amount, status, acquiring_fee"
                    + " FROM transactions WHERE rrn = ?", rrn);
            assertThat(rows).hasSize(1);
            var logged = rows.getFirst();
            assertThat(logged.get("pan")).isEqualTo(pan);
            assertThat(logged.get("stan")).isEqualTo(expectedStan);
            assertThat(logged.get("status")).isEqualTo("APPROVED");
            assertThat((BigDecimal) logged.get("amount")).isEqualByComparingTo("100");
            assertThat((BigDecimal) logged.get("acquiring_fee")).isEqualByComparingTo("2");
        });
        external.verify(1, getRequestedFor(urlEqualTo("/api/bin/400000")));
        external.verify(1, postRequestedFor(urlEqualTo("/api/simulator/merchant/fee")));
        assertThat(new RabbitAdmin(rabbitConnection).getQueueInfo("transaction-log-dlq").getMessageCount()).isZero();
    }

    private static JdbcTemplate database(String schema) {
        return new JdbcTemplate(new DriverManagerDataSource(
                postgres.getJdbcUrl() + "&currentSchema=" + schema, postgres.getUsername(), postgres.getPassword()));
    }

    private static Map<String, String> properties(String schema) {
        Map<String, String> properties = new HashMap<>();
        if (schema != null) {
            properties.put("spring.datasource.url", postgres.getJdbcUrl() + "&currentSchema=" + schema);
            properties.put("spring.datasource.username", postgres.getUsername());
            properties.put("spring.datasource.password", postgres.getPassword());
            properties.put("spring.flyway.schemas", schema);
        }
        properties.put("spring.rabbitmq.host", rabbit.getHost());
        properties.put("spring.rabbitmq.port", rabbit.getAmqpPort().toString());
        properties.put("spring.rabbitmq.username", rabbit.getAdminUsername());
        properties.put("spring.rabbitmq.password", rabbit.getAdminPassword());
        return properties;
    }

    private static ServiceProcess start(String name, Map<String, String> properties) throws Exception {
        ServiceProcess service = ServiceProcess.start(name, properties);
        services.add(service);
        return service;
    }

    @AfterAll
    static void stopChain() {
        for (ServiceProcess service : services.reversed()) {
            service.close();
        }
        if (rabbitConnection != null) {
            rabbitConnection.destroy();
        }
        external.stop();
    }
}
