package com.processing.e2e.tests;

import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.TestInfo;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;

import static com.processing.e2e.utils.E2EUtils.*;
import static org.junit.jupiter.api.Assertions.*;

@Execution(ExecutionMode.SAME_THREAD)
class E2ETests {

    @BeforeAll
    static void waitForStack() {
        awaitStack();
    }

    @AfterEach
    void saveEvidence(TestInfo test) {
        snapshot(test.getTestMethod().orElseThrow().getName());
    }

    @Test
    @DisplayName("SC-001: approved purchase reserves exactly the requested amount")
    void approvedPurchase() {
        String pan = createCard(10_000, 50_000, 500_000);
        ObjectNode request = purchase(pan, 1_500);
        var response = transact(request);

        assertApproved(response, request);
        assertMoney(pan, 8_500);
        assertLimits(pan, 1_500, 1_500);
        assertReservation(pan, response.body().path("rrn").asText(), 1_500);
        awaitTrace(request, response);
        awaitNotification(pan, "CardServiceReserveEvent", response.body().path("rrn").asText(), 1_500);
    }

    @Test
    @DisplayName("SC-002: insufficient funds returns 51 without a reservation")
    void insufficientFunds() {
        String pan = createCard(1_000, 50_000, 500_000);
        var before = state(pan);
        ObjectNode request = purchase(pan, 1_500);
        var response = transact(request);

        assertDeclined(response, request, "51");
        awaitTrace(request, response);
        assertUnchanged(pan, before);
    }

    @Test
    @DisplayName("SC-003: exceeding an accumulated limit returns 61 without changing counters")
    void limitExceeded() {
        String pan = createCard(10_000, 2_000, 20_000);
        ObjectNode first = purchase(pan, 1_500);
        var approved = transact(first);
        assertApproved(approved, first);
        awaitTrace(first, approved);
        awaitNotification(pan, "CardServiceReserveEvent", approved.body().path("rrn").asText(), 1_500);
        assertLimits(pan, 1_500, 1_500);
        var before = state(pan);

        ObjectNode request = purchase(pan, 1_000);
        var response = transact(request);
        assertDeclined(response, request, "61");
        assertAll("Declined purchase must preserve data and reach Logger",
                () -> assertUnchanged(pan, before),
                () -> awaitTrace(request, response));
    }

    @Test
    @DisplayName("SC-004: reversal restores funds and repeating its RRN cannot refund twice")
    void reversalIsIdempotent() {
        String pan = createCard(10_000, 50_000, 500_000);
        ObjectNode original = purchase(pan, 1_500);
        var approved = transact(original);
        assertApproved(approved, original);
        assertMoney(pan, 8_500);
        awaitTrace(original, approved);
        String rrn = approved.body().path("rrn").asText();
        awaitNotification(pan, "CardServiceReserveEvent", rrn, 1_500);

        var reversed = rollback(pan, rrn, 1_500);
        assertEquals(200, reversed.status(), reversed.body().toString());
        assertEquals("APPROVED", reversed.body().path("status").asText());
        assertEquals("00", reversed.body().path("responseCode").asText());
        assertEquals(rrn, reversed.body().path("rrn").asText());
        assertMoney(pan, 10_000);
        assertEquals(1, count("reservation_rollbacks", pan));
        awaitNotification(pan, "CardServiceRollbackEvent", rrn, 1_500);
        var afterReversal = state(pan);

        var duplicate = rollback(pan, rrn, 1_500);
        assertEquals(409, duplicate.status(), duplicate.body().toString());
        assertEquals(rrn, duplicate.body().path("rrn").asText());
        assertEquals("05", duplicate.body().path("responseCode").asText());
        assertEquals("DECLINED", duplicate.body().path("status").asText());
        assertEquals("ALREADY_ROLLED_BACK", duplicate.body().path("declineReason").asText());
        assertUnchanged(pan, afterReversal);
    }

    @Test
    @DisplayName("SC-005: unavailable Authorization declines without changing money or emitting card events")
    void authorizationUnavailable() {
        String pan = createCard(10_000, 50_000, 500_000);
        var before = state(pan);
        ObjectNode request = purchase(pan, 1_500);
        try {
            compose("stop", "authorization");
            awaitAuthorization(false);
            var response = transact(request);
            // Switch's documented authUnavailable response is 05 (96 is for publication failure).
            assertDeclined(response, request, "05");
            assertEquals("Authorization service unavailable", response.body().path("declineReason").asText());
            awaitTrace(request, response);
            assertUnchanged(pan, before);
        } finally {
            compose("start", "authorization");
            awaitAuthorization(true);
        }
    }
}
