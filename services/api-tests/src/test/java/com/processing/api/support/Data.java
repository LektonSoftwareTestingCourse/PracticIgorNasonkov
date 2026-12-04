package com.processing.api.support;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/** Mutable Jackson-compatible bodies: change just one field per negative case. */
public final class Data {
    public static final String UUID_PATTERN = "[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}";

    private Data() {
    }

    public static String digits(int length) {
        var result = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            result.append(ThreadLocalRandom.current().nextInt(10));
        }
        return result.toString();
    }

    public static String missingPan() {
        return "400004" + digits(10);
    }

    public static Map<String, Object> card(int daily, int monthly, int balance) {
        var body = new LinkedHashMap<String, Object>();
        body.put("bin", "400000");
        body.put("cardholderName", "API " + UUID.randomUUID().toString().replaceAll("[^a-f]", "").toUpperCase());
        body.put("currencyCode", "643");
        body.put("dailyLimit", daily);
        body.put("monthlyLimit", monthly);
        body.put("initialBalance", balance);
        return body;
    }

    public static Map<String, Object> authorization(String pan) {
        var body = new LinkedHashMap<String, Object>();
        body.put("mti", "0100");
        body.put("stan", digits(6));
        body.put("pan", pan);
        body.put("processingCode", "000000");
        body.put("amount", 100);
        body.put("currencyCode", "643");
        body.put("transmissionDateTime", Instant.now().toString());
        body.put("terminalId", "T" + digits(7));
        body.put("terminalType", "POS");
        body.put("merchantId", "M" + digits(14));
        body.put("mcc", "5411");
        body.put("acquirerId", "ACQ001");
        body.put("issuerId", "ISS001");
        return body;
    }

    public static Map<String, Object> transaction() {
        var body = authorization(missingPan());
        body.put("id", UUID.randomUUID().toString());
        body.put("rrn", digits(12));
        body.put("status", "APPROVED");
        body.put("authCode", "ABC123");
        body.put("declineReason", null);
        body.put("acquiringFee", 0);
        body.put("processingTimeMs", 1);
        // DB timestamp precision is microseconds; avoid false mismatches on redelivery.
        var now = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS).toString();
        body.put("createdAt", now);
        body.put("transmissionDateTime", now);
        return body;
    }

    public static Map<String, Object> reserve(int amount, String rrn) {
        return Map.of("amount", amount, "rrn", rrn);
    }

    public static Map<String, Object> rollback(String pan, int amount, String rrn) {
        return Map.of("pan", pan, "amount", amount, "rrn", rrn);
    }
}
