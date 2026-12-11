package com.processing.authorization.repositories;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@DataJpaTest(properties = "spring.jpa.hibernate.ddl-auto=update")
@Testcontainers
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class LimitUsageRepositoryIT {
    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired LimitUsageRepository repository;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactionManager;
    TransactionTemplate tx;
    String pan;

    @BeforeEach
    void clean() {
        tx = new TransactionTemplate(transactionManager);
        jdbc.execute("TRUNCATE limit_usage RESTART IDENTITY CASCADE");
        pan = String.format("%016d", UUID.randomUUID().getMostSignificantBits() & Long.MAX_VALUE).substring(0, 16);
    }

    @Test
    void insertsFirstUsage() {
        assertThat(upsert("100.00")).isEqualTo(1);
        assertAmounts("100.00");
    }

    @Test
    void accumulatesWithoutDuplicates() {
        upsert("100.00");
        assertThat(upsert("200.00")).isEqualTo(1);
        assertAmounts("300.00");
    }

    @Test
    void acceptsExactLimitAndRejectsOverflowWithoutChangingState() {
        upsert("900.00");
        assertThat(upsert("100.00")).isEqualTo(1);
        assertThat(upsert("0.01")).isZero();
        assertAmounts("1000.00");
    }

    private int upsert(String amount) {
        return tx.execute(status -> repository.upsertLimitUsage(pan, LocalDate.of(2026, 1, 15),
                new BigDecimal(amount), new BigDecimal("1000.00"), new BigDecimal("10000.00")));
    }

    private void assertAmounts(String amount) {
        tx.executeWithoutResult(status -> {
            var rows = repository.findAll();
            assertThat(rows).hasSize(1);
            assertThat(rows.getFirst().getPan()).isEqualTo(pan);
            assertThat(rows.getFirst().getDailyAmount()).isEqualByComparingTo(amount);
            assertThat(rows.getFirst().getMonthlyAmount()).isEqualByComparingTo(amount);
        });
    }
}
