package com.processing.e2e.utils;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.*;

public final class E2EUtils {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private static final String GATEWAY = config("e2e.gateway", "GATEWAY_URL", "http://localhost:8080");
    private static final String AUTH = config("e2e.authorization", "AUTH_URL", "http://localhost:8083");
    private static final String DB = config("e2e.db.url", "E2E_DB_URL", "jdbc:postgresql://localhost:5432/smp_db");
    private static final Duration TIMEOUT = Duration.ofSeconds(15);
    private static final List<String> CREATED_CARDS = new ArrayList<>();

    private E2EUtils() { }

    public record Reply(int status, JsonNode body) { }

    public record State(BigDecimal balance, BigDecimal daily, BigDecimal monthly,
                 long reservations, long rollbacks, long notifications) { }

    private static String config(String property, String environment, String fallback) {
        return System.getProperty(property, System.getenv().getOrDefault(environment, fallback));
    }

    public static void awaitStack() {
        await().alias("Gateway and database readiness").atMost(Duration.ofSeconds(90))
                .ignoreExceptions().untilAsserted(() -> {
                    assertEquals(200, send("GET", GATEWAY + "/health", null).status());
                    try (var connection = connection(); var statement = connection.createStatement()) {
                        statement.executeQuery("SELECT 1 FROM cards, limit_usage, transactions, card_notifications LIMIT 0");
                    }
                });
        awaitAuthorization(true);
    }

    public static String createCard(long balance, long daily, long monthly) {
        ObjectNode body = JSON.createObjectNode().put("bin", "400000").put("cardholderName", "E TWO E TEST")
                .put("currencyCode", "643").put("initialBalance", balance)
                .put("dailyLimit", daily).put("monthlyLimit", monthly);
        Reply reply = send("POST", GATEWAY + "/api/cards", body);
        assertEquals(201, reply.status(), reply.body().toString());
        String pan = reply.body().path("pan").asText();
        assertTrue(pan.matches("400000\\d{10}"), reply.body().toString());
        CREATED_CARDS.add(pan);
        return pan;
    }

    public static ObjectNode purchase(String pan, long amount) {
        return JSON.createObjectNode().put("mti", "0100")
                .put("stan", String.format("%06d", ThreadLocalRandom.current().nextInt(1_000_000)))
                .put("pan", pan).put("processingCode", "000000").put("amount", amount).put("currencyCode", "643")
                .put("transmissionDateTime", Instant.now().toString())
                .put("terminalId", UUID.randomUUID().toString().replace("-", "").substring(0, 8).toUpperCase())
                .put("terminalType", "POS").put("merchantId", "MERCH0000000001").put("mcc", "5411")
                .put("acquirerId", "ACQ001").put("issuerId", "ISS001");
    }

    public static Reply transact(ObjectNode request) {
        return send("POST", GATEWAY + "/api/transactions", request);
    }

    public static Reply rollback(String pan, String rrn, long amount) {
        ObjectNode request = JSON.createObjectNode().put("pan", pan).put("rrn", rrn).put("amount", amount);
        return send("POST", AUTH + "/api/internal/rollback", request);
    }

    public static void assertApproved(Reply reply, ObjectNode request) {
        assertEquals(200, reply.status(), reply.body().toString());
        assertEquals("APPROVED", reply.body().path("status").asText());
        assertEquals("00", reply.body().path("responseCode").asText());
        assertEquals(request.path("stan"), reply.body().path("stan"));
        assertTrue(reply.body().path("rrn").asText().matches("\\d{12}"), reply.body().toString());
        assertTrue(reply.body().path("authCode").asText().matches("[A-Z0-9]{6}"), reply.body().toString());
    }

    public static void assertDeclined(Reply reply, ObjectNode request, String code) {
        assertEquals(200, reply.status(), reply.body().toString());
        assertEquals("DECLINED", reply.body().path("status").asText());
        assertEquals(code, reply.body().path("responseCode").asText());
        assertEquals(request.path("stan"), reply.body().path("stan"));
        assertTrue(reply.body().path("rrn").isNull(), reply.body().toString());
        assertTrue(reply.body().path("authCode").isNull(), reply.body().toString());
    }

    public static void assertMoney(String pan, long expected) {
        // Gateway's card cache keys include query parameters but ignore Cache-Control.
        Reply card = send("GET", GATEWAY + "/api/cards/" + pan + "?e2e=" + UUID.randomUUID(), null);
        assertEquals(200, card.status(), card.body().toString());
        assertDecimal(expected, card.body().path("availableBalance").decimalValue());
        assertDecimal(expected, decimal("SELECT available_balance FROM cards WHERE pan = ?", pan));
    }

    public static void assertLimits(String pan, long daily, long monthly) {
        assertDecimal(daily, decimal("SELECT COALESCE(SUM(daily_amount), 0) FROM limit_usage WHERE pan = ?", pan));
        assertDecimal(monthly, decimal("SELECT COALESCE(MAX(monthly_amount), 0) FROM limit_usage WHERE pan = ?", pan));
    }

    public static void assertReservation(String pan, String rrn, long amount) {
        assertEquals(1, count("reservations", pan));
        assertDecimal(amount, decimal("SELECT reservation_amount FROM reservations WHERE pan = ? AND rrn = ?", pan, rrn));
    }

    public static State state(String pan) {
        return new State(decimal("SELECT available_balance FROM cards WHERE pan = ?", pan),
                decimal("SELECT COALESCE(SUM(daily_amount), 0) FROM limit_usage WHERE pan = ?", pan),
                decimal("SELECT COALESCE(MAX(monthly_amount), 0) FROM limit_usage WHERE pan = ?", pan),
                count("reservations", pan), count("reservation_rollbacks", pan),
                decimal("SELECT COUNT(*) FROM card_notifications WHERE payload ->> 'pan' = ?", pan).longValueExact());
    }

    public static void assertUnchanged(String pan, State before) {
        // Observe absence over a window, rather than passing before an asynchronous event arrives.
        await().alias("No money, counter, reservation or notification changes for " + pan)
                .during(Duration.ofSeconds(2)).atMost(TIMEOUT).untilAsserted(() -> {
                    assertEquals(before, state(pan));
                    assertMoney(pan, before.balance().longValueExact());
                });
    }

    public static void awaitTrace(ObjectNode request, Reply response) {
        await().alias("Logger trace for STAN " + request.path("stan").asText()).atMost(TIMEOUT).untilAsserted(() -> {
            Reply search = send("GET", GATEWAY + "/api/transactions/search?pan=" + request.path("pan").asText(), null);
            assertEquals(200, search.status(), search.body().toString());
            JsonNode found = null;
            for (JsonNode transaction : search.body().path("transactions")) {
                if (request.path("stan").equals(transaction.path("stan"))
                        && request.path("terminalId").equals(transaction.path("terminalId"))) {
                    assertNull(found, "Duplicate logger records");
                    found = transaction;
                }
            }
            assertNotNull(found, search.body().toString());
            assertEquals(request.path("mti"), found.path("mti"));
            assertEquals(response.body().path("status"), found.path("status"));
            assertEquals(response.body().path("rrn"), found.path("rrn"));
            assertEquals(response.body().path("authCode"), found.path("authCode"));
            assertEquals(0, request.path("amount").decimalValue().compareTo(found.path("amount").decimalValue()));
            assertEquals(1, decimal("SELECT COUNT(*) FROM transactions WHERE pan = ? AND stan = ? AND terminal_id = ?",
                    request.path("pan").asText(), request.path("stan").asText(),
                    request.path("terminalId").asText()).longValueExact());
        });
    }

    public static void awaitNotification(String pan, String type, String rrn, long amount) {
        await().alias("Notification " + type + " for " + rrn).atMost(TIMEOUT).untilAsserted(() ->
                assertEquals(1, decimal("SELECT COUNT(*) FROM card_notifications WHERE payload ->> 'pan' = ? "
                        + "AND event_type = ? AND payload ->> 'rrn' = ? AND (payload ->> 'amount')::numeric = ?::numeric",
                        pan, type, rrn, Long.toString(amount)).longValueExact()));
    }

    public static long count(String table, String pan) {
        if (!table.equals("reservations") && !table.equals("reservation_rollbacks")) {
            throw new IllegalArgumentException("Unsupported table: " + table);
        }
        return decimal("SELECT COUNT(*) FROM " + table + " WHERE pan = ?", pan).longValueExact();
    }

    private static void assertDecimal(long expected, BigDecimal actual) {
        assertEquals(0, BigDecimal.valueOf(expected).compareTo(actual), "Expected " + expected + ", got " + actual);
    }

    private static Connection connection() throws SQLException {
        return DriverManager.getConnection(DB, config("e2e.db.user", "DB_USER", "smp_user"),
                config("e2e.db.password", "DB_PASSWORD", "smp_password"));
    }

    private static BigDecimal decimal(String sql, String... parameters) {
        try (var connection = connection(); var statement = connection.prepareStatement(sql)) {
            statement.setQueryTimeout(5);
            for (int i = 0; i < parameters.length; i++) {
                statement.setString(i + 1, parameters[i]);
            }
            try (var result = statement.executeQuery()) {
                assertTrue(result.next(), "Missing database row: " + sql);
                return result.getBigDecimal(1).stripTrailingZeros();
            }
        } catch (SQLException e) {
            throw new AssertionError("Database assertion failed: " + sql, e);
        }
    }

    private static Reply send(String method, String url, JsonNode body) {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(45))
                .header("Content-Type", "application/json").header("Cache-Control", "no-cache")
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body.toString())).build();
        try {
            var response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
            JsonNode parsed = JSON.readTree(response.body());
            if (method.equals("POST")) {
                ObjectNode entry = JSON.createObjectNode().put("time", Instant.now().toString())
                        .put("method", method).put("url", url).put("httpStatus", response.statusCode());
                entry.set("request", body);
                entry.set("response", parsed);
                evidence("http.jsonl", entry.toString());
            }
            return new Reply(response.statusCode(), parsed);
        } catch (IOException e) {
            throw new IllegalStateException("HTTP request failed: " + method + " " + url, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("HTTP request interrupted", e);
        }
    }

    private static void evidence(String file, String content) {
        Path directory = Path.of(System.getProperty("e2e.evidence", "target/e2e-evidence"));
        try {
            Files.createDirectories(directory);
            Files.writeString(directory.resolve(file), content + System.lineSeparator(),
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot save E2E evidence", e);
        }
    }

    public static void snapshot(String scenario) {
        try (var connection = connection()) {
            for (String pan : CREATED_CARDS) {
                ObjectNode data = JSON.createObjectNode().put("time", Instant.now().toString())
                        .put("scenario", scenario).put("pan", pan);
                for (String table : List.of("cards", "limit_usage", "reservations", "reservation_rollbacks",
                        "transactions", "card_notifications")) {
                    String condition = table.equals("card_notifications") ? "payload ->> 'pan'" : "pan";
                    String sql = "SELECT row_to_json(t)::text FROM " + table + " t WHERE " + condition + " = ?";
                    var rows = data.putArray(table);
                    try (var statement = connection.prepareStatement(sql)) {
                        statement.setString(1, pan);
                        try (var result = statement.executeQuery()) {
                            while (result.next()) {
                                rows.add(JSON.readTree(result.getString(1)));
                            }
                        }
                    }
                }
                evidence(scenario + ".jsonl", data.toString());
            }
            CREATED_CARDS.clear();
        } catch (SQLException | IOException e) {
            throw new IllegalStateException("Cannot save database snapshot", e);
        }
    }

    public static void awaitAuthorization(boolean available) {
        await().alias("Authorization available=" + available).atMost(Duration.ofSeconds(90)).until(() -> {
            try {
                return (send("GET", AUTH + "/health", null).status() == 200) == available;
            } catch (IllegalStateException e) {
                return !available;
            }
        });
    }

    public static void compose(String action, String service) {
        Path root = Path.of(System.getProperty("user.dir")).toAbsolutePath();
        while (root != null && !Files.exists(root.resolve("docker-compose.yaml"))) {
            root = root.getParent();
        }
        assertNotNull(root, "Cannot locate docker-compose.yaml");
        Path log = null;
        try {
            log = Files.createTempFile("e2e-compose-", ".log");
            Process process = new ProcessBuilder("docker", "compose", action, service).directory(root.toFile())
                    .redirectErrorStream(true).redirectOutput(log.toFile()).start();
            await().alias("docker compose " + action + " " + service).atMost(Duration.ofSeconds(90))
                    .until(() -> !process.isAlive());
            assertEquals(0, process.exitValue(), Files.readString(log));
        } catch (IOException e) {
            throw new IllegalStateException("Cannot run Docker Compose", e);
        } finally {
            if (log != null) {
                try {
                    Files.deleteIfExists(log);
                } catch (IOException e) {
                    log.toFile().deleteOnExit();
                }
            }
        }
    }
}
