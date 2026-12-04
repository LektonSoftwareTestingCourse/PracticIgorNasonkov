package com.processing.transactionlogger.config;

import com.processing.common.dto.transactionlogger.TransactionRequest;
import com.processing.common.dto.transactionlogger.TransactionStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.support.converter.Jackson2JsonMessageConverter;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.RabbitMQContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;

@SpringBootTest
@Testcontainers
@Import(TransactionLoggerRabbitMQIT.JsonConfiguration.class)
class TransactionLoggerRabbitMQIT {
    @Container
    @ServiceConnection
    static RabbitMQContainer rabbit = new RabbitMQContainer("rabbitmq:3.13-management-alpine");
    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired RabbitTemplate template;
    @Autowired JdbcTemplate jdbc;

    @TestConfiguration(proxyBeanMethods = false)
    static class JsonConfiguration {
        @Bean
        Jackson2JsonMessageConverter jsonConverter() {
            return new Jackson2JsonMessageConverter();
        }
    }

    @BeforeEach
    void prepare() {
        RabbitAdmin admin = new RabbitAdmin(template.getConnectionFactory());
        admin.purgeQueue(RabbitMQConfig.QUEUE);
        admin.purgeQueue(RabbitMQConfig.DLQ_QUEUE);
        jdbc.execute("TRUNCATE transactions RESTART IDENTITY CASCADE");
    }

    @Test
    void rejectsPoisonImmediatelyAndProcessesNextValidMessage() {
        byte[] poison = "{not-json".getBytes(StandardCharsets.UTF_8);
        MessageProperties properties = new MessageProperties();
        properties.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        template.send(RabbitMQConfig.EXCHANGE, RabbitMQConfig.ROUTING_KEY, new Message(poison, properties));
        await().atMost(5, SECONDS).pollInterval(100, MILLISECONDS).untilAsserted(() -> {
            Message deadLetter = template.receive(RabbitMQConfig.DLQ_QUEUE);
            assertThat(deadLetter).isNotNull();
            assertThat(deadLetter.getBody()).isEqualTo(poison);
            assertThat(deadLetter.getMessageProperties().getHeaders()).containsKey("x-death");
        });
        assertThat(template.receive(RabbitMQConfig.QUEUE)).isNull();

        UUID id = UUID.randomUUID();
        String rrn = String.format("%012d", id.getMostSignificantBits() & 0x7fffffffL);
        String stan = rrn.substring(6);
        TransactionRequest request = new TransactionRequest(id, "0200", stan, rrn,
                "4000000000000002", "000000", new BigDecimal("100.00"), "643", "TERM0001",
                "POS", "MERCHANT1", "5411", "ACQ1", "ISSUER1", BigDecimal.ZERO,
                TransactionStatus.APPROVED, null, "123456", 10, Instant.now(), Instant.now());
        template.convertAndSend(RabbitMQConfig.EXCHANGE, RabbitMQConfig.ROUTING_KEY, request);
        await().atMost(5, SECONDS).pollInterval(100, MILLISECONDS).untilAsserted(() ->
                assertThat(jdbc.queryForObject("SELECT count(*) FROM transactions WHERE rrn = ?", Long.class, rrn))
                        .isEqualTo(1L));
    }
}
