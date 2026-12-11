package com.processing.apitests.support;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

public final class Data {
    public static final ObjectMapper JSON = new ObjectMapper();

    private Data() { }

    public static ObjectNode object() { return JSON.createObjectNode(); }
    public static String digits(int count) {
        StringBuilder result = new StringBuilder(count);
        for (int i = 0; i < count; i++) { result.append(ThreadLocalRandom.current().nextInt(10)); }
        return result.toString();
    }
    public static String unknownPan() { return "999999" + digits(10); }
    public static String token(int length) { return UUID.randomUUID().toString().replace("-", "").substring(0, length); }

    public static ObjectNode card(int balance, int daily, int monthly) {
        return object().put("bin", "400000").put("cardholderName", "API TEST " + token(8).toUpperCase()
                        .replaceAll("[0-9]", "A"))
                .put("currencyCode", "643").put("dailyLimit", daily)
                .put("monthlyLimit", monthly).put("initialBalance", balance);
    }

    public static ObjectNode authorization(String pan) {
        return object().put("mti", "0100").put("stan", digits(6)).put("pan", pan)
                .put("processingCode", "000000").put("amount", 100).put("currencyCode", "643")
                .put("transmissionDateTime", Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MILLIS).toString())
                .put("terminalId", token(8))
                .put("terminalType", "POS").put("merchantId", token(15)).put("mcc", "5411")
                .put("acquirerId", "ACQ001");
    }

    public static ObjectNode internalAuthorization(String pan) {
        return authorization(pan).put("issuerId", "ISS001");
    }

    public static ObjectNode transaction() {
        ObjectNode tx = internalAuthorization(unknownPan());
        return tx.put("id", UUID.randomUUID().toString()).put("rrn", digits(12))
                .put("status", "APPROVED").putNull("declineReason").put("authCode", "ABC123")
                .put("acquiringFee", 0).put("processingTimeMs", 1)
                .put("createdAt", Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MILLIS).toString());
    }

    public static ObjectNode reserve(String rrn, int amount) {
        return object().put("rrn", rrn).put("amount", amount);
    }

    public static ObjectNode rollback(String pan, String rrn, int amount) {
        return reserve(rrn, amount).put("pan", pan);
    }

    public static void set(ObjectNode node, String field, Object value) {
        if (value == null) { node.putNull(field); }
        else if (value instanceof Number) { node.put(field, new BigDecimal(value.toString())); }
        else { node.put(field, value.toString()); }
    }
}
