package com.abcbank.transaction.performance;

import java.math.BigDecimal;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.node.ObjectNode;

import static com.abcbank.transaction.performance.LoadGenerator.JSON;
import static com.abcbank.transaction.performance.LoadGenerator.classify;
import static com.abcbank.transaction.performance.RunStatistics.Outcome.*;
import static org.junit.jupiter.api.Assertions.*;

class PerformanceTest {
    @Test
    void spikeOnlyChangesConcurrencyInTheMiddleOfOneBatch() {
        var input = settings().put("scenario", "spike");
        assertThrows(IllegalArgumentException.class, () -> LoadPlan.parse(input));
        assertEquals(210, LoadPlan.batch(input).seconds());
        assertEquals(0, LoadGenerator.spikeStage(59_999_999_999L));
        assertEquals(1, LoadGenerator.spikeStage(60_000_000_000L));
        assertEquals(1, LoadGenerator.spikeStage(89_999_999_999L));
        assertEquals(2, LoadGenerator.spikeStage(90_000_000_000L));
    }

    @Test
    void onlyBatchModeAllowsAnHourAndStillEnforcesTheRequestBudget() {
        var plan = settings().put("seconds", 3600).put("rate", 50).put("sleepMs", 0);
        assertEquals(3600, LoadPlan.batch(plan).seconds());
        assertThrows(IllegalArgumentException.class, () -> LoadPlan.parse(plan));
        assertThrows(IllegalArgumentException.class, () -> LoadPlan.batch(plan.put("rate", 56)));
        assertThrows(IllegalArgumentException.class, () -> LoadPlan.batch(plan.put("rate", 0)));
    }


    private ObjectNode settings() {
        return JSON.createObjectNode().put("scenario", "transfer").put("users", 3)
                .put("seconds", 10).put("warmup", 0).put("ramp", 0).put("sleepMs", 10)
                .put("rate", 0).put("accounts", 12).put("opening", "100.00")
                .put("amount", "0.01").put("hot", 100).put("repeats", 50).put("seed", 42);
    }

    @Test
    void databaseHostCannotOverrideTheTestSchema() {
        assertTrue(TestLedger.jdbcUrl("mysql.internal").startsWith("jdbc:mysql://mysql.internal:3306/core_banking_test?"));
        assertThrows(IllegalArgumentException.class, () -> TestLedger.jdbcUrl("mysql/core_banking?"));
        assertThrows(IllegalArgumentException.class, () -> TestLedger.jdbcUrl("mysql:3306"));
    }

    @Test
    void enforcesLimitsBeforePreparingAccounts() {
        assertThrows(IllegalArgumentException.class, () -> LoadPlan.parse(settings().put("users", 301)));
        assertThrows(IllegalArgumentException.class, () -> LoadPlan.parse(settings().put("rate", 50)));
        assertThrows(IllegalArgumentException.class, () -> LoadPlan.parse(settings().put("amount", "0.001")));
        assertThrows(IllegalArgumentException.class, () -> LoadPlan.parse(settings()
                .put("scenario", "receipt").put("amount", "101")));
        ObjectNode rate = settings().put("sleepMs", 0).put("rate", 5000).put("seconds", 40);
        assertEquals(new BigDecimal("0.01"), LoadPlan.parse(rate).amount());
        assertThrows(IllegalArgumentException.class, () -> LoadPlan.parse(rate.put("seconds", 41)));
    }

    @Test
    void replaysReuseTheSamePaymentEvenIfTheOddRequestStartsFirst() {
        LoadPlan plan = LoadPlan.parse(settings());
        var generator = new LoadGenerator(plan);
        var ledger = new TestLedger(plan);
        var replay = generator.payment(ledger, 1, false);
        assertSame(replay, generator.payment(ledger, 0, false));
        assertEquals(ledger.account(0), replay.to());
        assertNotEquals(replay.from(), replay.to());
        var debit = generator.payment(ledger, 2, true);
        assertEquals(ledger.account(0), debit.from());
        assertNotEquals(debit.from(), debit.to());
        assertNotEquals(debit.id(), replay.id());
    }

    @Test
    void distinguishesFirstPostingFromReplayAndConflictingResponse() {
        var ledger = new TestLedger(LoadPlan.parse(settings()));
        var payment = ledger.payment(0, 0, 1);
        var success = JSON.createObjectNode().put("status_code", "0000")
                .put("transaction_status", "SUCCESS").put("transaction_id", payment.id());
        var rejected = JSON.createObjectNode().put("status_code", "2002");
        assertEquals(POSTED, classify(success, payment));
        assertEquals(REPLAY, classify(success, payment));
        assertEquals(CONFLICT, classify(rejected, payment));
        var next = ledger.payment(1, 0, 1);
        assertEquals(ERROR, classify(success, next));
        assertEquals(REJECTED, classify(rejected, next));
        assertEquals(REJECTED_REPLAY, classify(rejected, next));
        assertEquals(ERROR, classify(JSON.createObjectNode().put("status_code", "9002"), next));
    }

    @Test
    void throughputExcludesMissedSlotsAndCountsEachPostingOnce() {
        var stats = new RunStatistics();
        stats.start(System.nanoTime() - 1_000_000_000L);
        stats.record("transfer", POSTED, 1_000_000, 500_000);
        stats.record("transfer", REPLAY, 2_000_000, 500_000);
        stats.record("balance", READ, 3_000_000, -1);
        stats.skip(true);
        stats.skip(false);
        stats.sample(true);
        var result = stats.summary();
        assertEquals(3, result.requests());
        assertEquals(2, result.dropped());
        assertEquals(1, result.late());
        assertEquals(1, result.busy());
        assertEquals(2, result.endpoints().get("transfer").p99(), 0.01);
        assertEquals(3, result.endpoints().get("balance").p95(), 0.01);
        assertEquals(2, result.scheduled().requests());
        assertEquals(2.5, result.scheduled().p99(), 0.05);
        assertEquals(1, result.posted());
        assertEquals(3 * result.tps(), result.rps(), 0.0001);
        assertEquals(3, result.p99(), 0.01);
        assertEquals(1, result.points().size());
    }
}
