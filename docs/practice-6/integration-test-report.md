# Практика 6 — отчёт по интеграционным тестам

## 1. Граница уровней

Unit-тесты проверяют бизнес-решения изолированно и используют mock-репозитории. В частности,
`upsertLimitUsage` в практике 4 мокался. Добавленные проверки используют PostgreSQL и нативный
`INSERT ... ON CONFLICT`, поэтому тест выявляет ошибки диалекта и атомарности. H2 не является
эквивалентом PostgreSQL: частичный уникальный индекс миграции Card Management с условием
`WHERE status != 'DELETED'` и PostgreSQL-специфичный SQL могут не воспроизводиться на H2.

## 2. Persistence checklist

`CardRepositoryIT` содержит проверки round-trip, активного PAN-дубликата, повторного использования PAN после
статуса `DELETED` и запуска миграций на чистом PostgreSQL. `LimitUsageRepositoryIT` содержит первый
upsert, накопление и границу дневного лимита. Каждый Arrange/Act/Assert
выполняется в отдельной транзакции. В Authorization схема таблицы создаётся Hibernate (`ddl-auto=update`),
а Flyway управляет только sequence.

## 3. Изоляция

Контейнер статический и живёт один класс тестов. Перед каждым тестом выполняется `TRUNCATE ...
RESTART IDENTITY CASCADE`; PAN генерируется заново. RabbitMQ-очереди очищаются перед проверкой DLQ.
Асинхронные проверки в проектных E2E-тестах используют Awaitility; `Thread.sleep` не применяется.

## 4. Планируемая цепочка задания 3 (пока не реализована)

```text
Switch -> Authorization -> Card Management -> RabbitMQ -> Transaction Logger
           |                  |                  |
        PostgreSQL          PostgreSQL        PostgreSQL
```

PostgreSQL и RabbitMQ — managed-зависимости, поднимаемые Testcontainers. BIN lookup и Merchant
Acquirer — unmanaged-зависимости и должны заменяться WireMock-стабами в полном compose-прогоне.

## 5. Фактический статус проверки

Практика пока не завершена: нет сквозного интеграционного теста и CI job с двойным прогоном.
Сравнение с H2 локально не выполнено; рассуждение выше не является результатом эксперимента.
Компиляция первых двух тестов успешна на JDK 21. Первый `verify` Transaction Logger остановился
на двух ошибках существующего `GlobalExceptionHandlerTest`. Прогон с выбором только интеграционных
тестов остановился на старте `CardRepositoryIT`: Testcontainers 1.20.4 не смог подключиться к
Docker Desktop 29 (HTTP 400 у NpipeSocketClientProviderStrategy). Успешный запуск контейнерных
проверок и детерминизм двух прогонов пока не подтверждены.
