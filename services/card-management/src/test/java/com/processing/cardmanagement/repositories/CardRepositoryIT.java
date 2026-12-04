package com.processing.cardmanagement.repositories;

import com.processing.cardmanagement.exceptions.PanCollisionException;
import com.processing.cardmanagement.mappers.CardExpiryDateMapper;
import com.processing.cardmanagement.mappers.CardPersistenceMapperImpl;
import com.processing.cardmanagement.models.Card;
import com.processing.cardmanagement.models.CardStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.YearMonth;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DataJpaTest
@Testcontainers
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({CardRepositoryPersistenceAdapter.class, CardPersistenceMapperImpl.class, CardExpiryDateMapper.class})
class CardRepositoryIT {
    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired CardRepository repository;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactionManager;
    TransactionTemplate tx;

    @BeforeEach
    void clean() {
        tx = new TransactionTemplate(transactionManager);
        jdbc.execute("TRUNCATE cards RESTART IDENTITY CASCADE");
    }

    @Test
    void roundTrip() {
        Card card = card();
        tx.executeWithoutResult(status -> repository.create(card));
        Card found = tx.execute(status -> repository.findByPan(card.pan()).orElseThrow());
        assertThat(found).usingRecursiveComparison()
                .withComparatorForType(BigDecimal::compareTo, BigDecimal.class).isEqualTo(card);
    }

    @Test
    void rejectsActivePanDuplicate() {
        Card card = card();
        tx.executeWithoutResult(status -> repository.create(card));
        assertThatThrownBy(() -> tx.executeWithoutResult(status -> repository.create(card.copyWithPan(card.pan()))))
                .isInstanceOf(PanCollisionException.class);
        assertThat((Long) tx.execute(status -> repository.countAllCards())).isEqualTo(1L);
    }

    @Test
    void reusesDeletedPan() {
        Card card = card();
        tx.executeWithoutResult(status -> repository.create(card.deleted()));
        tx.executeWithoutResult(status -> repository.create(card.copyWithPan(card.pan())));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cards WHERE pan = ?", Long.class, card.pan()))
                .isEqualTo(2L);
    }

    private Card card() {
        String pan = "400000" + String.format("%010d", UUID.randomUUID().getMostSignificantBits() & 0x7fffffffL);
        return new Card(UUID.randomUUID(), pan, "400000", "INTEGRATION TEST", YearMonth.of(2030, 12),
                CardStatus.ACTIVE, "643", new BigDecimal("1000.00"), new BigDecimal("10000.00"),
                new BigDecimal("5000.00"), "test-bank", Instant.parse("2026-01-01T00:00:00Z"));
    }
}
