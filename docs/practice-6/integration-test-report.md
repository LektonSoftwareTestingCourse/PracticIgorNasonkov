# Практика 6 — отчёт по интеграционным тестам

## 1. Граница уровней и сравнение с H2

Unit-тесты практики 4 проверяют бизнес-решения изолированно: статусы карт, отказы, вычисления и
ветвления оркестрации. Репозитории, HTTP-клиенты и брокер там заменены mock-объектами.
Например, `upsertLimitUsage` возвращал настроенный Mockito результат; SQL вообще не выполнялся.
В `LimitUsageRepositoryIT` вызывается тот же репозиторий, но настоящий `INSERT ... ON CONFLICT`
исполняется PostgreSQL. Проверяются реально закоммиченные суммы, количество строк и отказ без
изменения состояния. Это проверка диалекта и атомарного SQL-обновления, не нагрузочный тест конкуренции.

### Почему H2 недостаточно

Сравнение выполнено на JDK 21 и H2 **2.4.240**, JDBC URL с `MODE=PostgreSQL`:

1. Создана таблица из настоящей миграции V5.1; выполнена команда частичного индекса из V5.8:
   `CREATE UNIQUE INDEX uk_cards_pan ON cards (pan) WHERE cards.status != 'DELETED'`.
   H2 отвергла её с **SQLState 42000** (синтаксическая ошибка). PostgreSQL применяет V5.1–V5.8 при старте IT.
2. Flyway отключён, Hibernate `create-drop` построил схему из **реального `CardEntity`**:
   сохранение и чтение карты прошли; второй активный PAN был отвергнут с **23505**, как в PostgreSQL.
3. Первая карта переведена в `DELETED` отдельной транзакцией. Новая карта с тем же PAN на H2
   **также отвергнута с 23505**, тогда как PostgreSQL после V5.8 разрешает это действие.

Вывод: round-trip и обычный дубликат на H2 могут быть зелёными, скрывая отличие схемы. Сгенерированный
из entity безусловный unique constraint не эквивалентен реальному частичному индексу.
Разовый эксперимент выполнялся вне репозитория, H2 не добавлена в зависимости и не участвует в CI.

## 2. Persistence checklist

| Проверка | Где проверяется |
|---|---|
| Round-trip всех полей карты, включая денежные значения | `CardRepositoryIT.roundTrip` |
| Запрет второго активного PAN | `CardRepositoryIT.rejectsActivePanDuplicate`, `PanCollisionException`, одна строка после отказа |
| Повторное использование PAN карты `DELETED` | `CardRepositoryIT.reusesDeletedPan`, две физические строки |
| Миграции V5.1–V5.8 на пустой БД | Новый PostgreSQL-контейнер `CardRepositoryIT`, Flyway включён, Hibernate `validate` |
| Первый upsert | `LimitUsageRepositoryIT.insertsFirstUsage` |
| Повторный upsert без дубликатов и потери сумм | `LimitUsageRepositoryIT.accumulatesWithoutDuplicates` |
| Точный дневной лимит и превышение на 0.01 без изменения состояния | `LimitUsageRepositoryIT.acceptsExactLimitAndRejectsOverflowWithoutChangingState` |
| Коммиты, а не общий rollback теста | `Propagation.NOT_SUPPORTED`, отдельные вызовы `TransactionTemplate` для Arrange/Act/Assert |
| Сквозные внутренние эффекты | `TransactionChainIT`: лимиты, резерв, доступный баланс, асинхронная запись по RRN |
| Битый JSON → DLQ и продолжение обработки | `TransactionLoggerRabbitMQIT`: исходные байты, `x-death.count=1`, причина `rejected`, следующая валидная запись в БД |

В Authorization таблицу `limit_usage` создаёт Hibernate (`ddl-auto=update`), Flyway управляет только
sequence. Поэтому здесь проверяется совместимость entity и нативного запроса с PostgreSQL, а не
полнота миграций таблицы.

## 3. Изоляция и детерминизм

- В репозиторных и отдельном брокерном тесте PostgreSQL 16 и RabbitMQ 3.13 объявлены статическими
  `@Container`: по экземпляру на класс, без singleton-контейнеров всего набора и без reuse между прогонами.
  Сквозная цепочка использует отдельный Docker Compose-проект, создаваемый Maven перед тестом
  и удаляемый вместе с volumes после него.
- Перед тестом — `TRUNCATE ... RESTART IDENTITY CASCADE`; перед брокерными проверками — purge
  основной очереди и DLQ. Контейнеры не подключены к данным рабочего Docker Compose.
- PAN генерируется на тест (в цепочке — реальным API Card Management), STAN — случайный шестизначный.
  RRN уникально выделяет **Authorization** из PostgreSQL sequence; входящий DTO RRN не содержит.
- Arrange/Act/Assert не находятся в общей тестовой транзакции. Цепочка вызывает настоящие HTTP API,
  а проверки читает новыми JDBC-соединениями после коммитов сервисов.
- Асинхронные проверки используют Awaitility: максимум **5 секунд**, интервал **100 мс**.
  `Thread.sleep` нет. Готовность окружения проверяет `docker compose up --wait` с отдельным
  таймаутом 180 секунд и healthchecks, это не ожидание сообщения.
- DLQ проверяется сразу, до TTL 60 секунд; сообщение извлекается один раз, assertions выполняются
  после ожидания, чтобы повторный polling не потерял уже извлечённое сообщение.
- В Testcontainers порты динамические. У Compose-цепочки отдельные локальные порты:
  PostgreSQL 15432, RabbitMQ 15673, WireMock 18090, Card Management 18081, Switch 18082.
  Их можно переопределить Maven-свойствами `integration.postgres.port`, `integration.rabbitmq.port`,
  `integration.wiremock.port`, `integration.cards.port`, `integration.switch.port`;
  имя проекта — `integration.compose.project` (по умолчанию `smp-integration-tests`).
  Сервисы запускаются из production JAR, собранных текущим Maven reactor, в Java 21-контейнерах.
  Существующая тестовая настройка JSON/DLX подключается к Switch и Logger через штатный Spring
  initializer из тестового `META-INF/spring.factories`, без собственного launcher и без изменения production-кода.
  Сохранение логов контейнеров отключено (`logging.driver=none`), выгрузки логов и артефактов в CI нет.

## 4. Реализованная цепочка задания 3

```mermaid
flowchart LR
    Test[TransactionChainIT] -->|POST /api/internal/route| Switch
    Switch -->|HTTP| Authorization
    Authorization -->|HTTP: карта и резерв| Cards[Card Management]
    Authorization -->|GET /api/bin/400000| BIN[WireMock: BIN Lookup — unmanaged]
    Switch -->|POST /api/simulator/merchant/fee| Merchant[WireMock: Merchant Acquirer — unmanaged]
    Switch -->|JSON transaction.log| Rabbit[RabbitMQ — managed / Compose]
    Rabbit --> Logger[Transaction Logger]
    Cards --> CardDB[PostgreSQL schema cards — managed]
    Authorization --> AuthDB[PostgreSQL schema auth — managed]
    Logger --> LogDB[PostgreSQL schema logger — managed]
```

В одном PostgreSQL-контейнере используются три изолированные схемы. Это исключает пересечения
Flyway history и управление Hibernate/Flyway чужими таблицами. Оба внешних контракта обслуживает
один WireMock на динамическом порту; тест проверяет, что каждый стаб реально вызван ровно один раз.

Сценарий: API создаёт и активирует карту с балансом 5000, лимитами 1000/10000; в Switch отправляется
операция на 100. Проверяются `APPROVED`, код `00`, STAN и RRN ответа; в Authorization — дневная и
месячная суммы 100; в Card Management — `RESERVED` на 100 и баланс 4900; в Transaction Logger через
Awaitility — тот же RRN, PAN, STAN, сумма 100, статус и комиссия 2. DLQ остаётся пустой.

## 5. Запуск, CI и фактические результаты

Требования: JDK 21, Maven, запущенный Docker с Linux-контейнерами и Docker Compose с поддержкой `up --wait`.
Предварительно запускать полный стек СМП не требуется: Maven автоматически поднимает отдельное
окружение из `services/integration-tests/compose.yaml` с готовыми JAR (без повторной сборки в Docker).
Из корня репозитория:

```bash
mvn -B -f services/pom.xml -Pintegration-tests verify -Dcheckstyle.skip=true '-Dtest=*Test,!GlobalExceptionHandlerTest' -Dsurefire.failIfNoSpecifiedTests=false
mvn -B -f services/pom.xml -Pintegration-tests verify -Dcheckstyle.skip=true '-Dtest=*Test,!GlobalExceptionHandlerTest' -Dsurefire.failIfNoSpecifiedTests=false
```

Профиль включает common, Card Management, Authorization, Switch, Transaction Logger и модуль
`integration-tests`. Суффикс `*IT` выполняет Maven Failsafe на фазе `verify`; unit-тесты продолжает
выполнять Surefire. Checkstyle запускается отдельно существующим CI и пропускается именно в этой команде;
остальные unit-тесты и JaCoCo quality gate Switch не пропускаются. Явный шаблон `*Test` не позволяет
Surefire повторно запускать интеграционные `*IT`: их запускает только Failsafe.

В тестовом модуле `exec-maven-plugin` вызывает Compose на `pre-integration-test`, затем Failsafe
выполняет тест, а `post-integration-test` удаляет окружение (`down --volumes --remove-orphans`).
Обычное падение теста сообщается на `verify`, уже после очистки. При ошибке старта/прерывании Maven
локально нужно выполнить очистку вручную; Actions выполняет её отдельным шагом `if: always()`:

```bash
docker compose -p smp-integration-tests -f services/integration-tests/compose.yaml down --volumes --remove-orphans
```

Известный дефект валидации можно воспроизвести отдельно (ожидаются два падения, не зелёный результат):

```bash
mvn -B -f services/pom.xml -Ptransaction-logger test -Dtest=GlobalExceptionHandlerTest -Dsurefire.failIfNoSpecifiedTests=false
```

Отдельный прогон на неизменённом Logger подтверждает **2 failures из 2 тестов** (не errors),
оба связаны с отсутствием object-level сообщения в ответе. Вывод сохранён локально в
`run_logs/practice6-validation-defect.log`. Тесты и production-обработчик не изменены.

Workflow [`.github/workflows/integration-tests.yml`](../../.github/workflows/integration-tests.yml)
содержит job **`integration-tests`**: два последовательных `mvn verify` на одном runner без `clean`,
обязательная очистка Compose после каждого прогона, без сохранения логов и загрузки артефактов. Запуск — push в ветку
`practice-6` / `practice-6-*`, pull request с изменениями сервисов или вручную `workflow_dispatch`.
