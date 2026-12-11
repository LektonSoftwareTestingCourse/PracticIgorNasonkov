# API-тесты СМП — отчёт по практике 5

## 1. Покрытие

### 1.1. Объект и результат тестирования

Объект тестирования — синхронные HTTP-интерфейсы системы массового процессинга: Gateway, Card Management, Switch, Authorization, Transaction Logger, Terminal Simulator, Merchant Acquirer и BIN Lookup.

Набор размещён в [`services/api-tests`](../../services/api-tests) и подключён Maven-профилем `api-tests` в [`services/pom.xml`](../../services/pom.xml). Используются Java 21, JUnit Jupiter 5.11.4, REST-assured 5.4.0, Hamcrest 2.2, Awaitility 4.2.2, Jackson 2.18.2 и JSON Schema Validator 5.4.0.

Набор является регрессионной проверкой текущей реализации. Отличия от спецификации зафиксированы в разделе 4.

**Подтверждённый результат основного набора: 369 проверок, 0 failures, 0 errors, 0 skipped.** Основание — XML-отчёты Surefire в [`target/manual-run/final-baseline`](../../services/api-tests/target/manual-run/final-baseline). Число учитывает отдельные вызовы параметризованных тестов.

| Класс | Количество проверок | Результат указанного прогона |
|---|---:|---|
| `AuthorizationApiTest` | 19 | PASS |
| `BinLookupApiTest` | 7 | PASS |
| `CardsApiTest` | 47 | PASS |
| `DashboardAndHealthApiTest` | 14 | PASS |
| `InternalValidationApiTest` | 55 | PASS |
| `LoggerApiTest` | 75 | PASS |
| `ReservationsApiTest` | 13 | PASS |
| `RoutesApiTest` | 7 | PASS |
| `SearchApiTest` | 34 | PASS |
| `SimulatorApiTest` | 23 | PASS |
| `TransactionValidationApiTest` | 75 | PASS |
| **Итого** | **369** | **PASS** |

### 1.2. Матрица HTTP-операций

Статусы в таблице — ожидания реализованных проверок, а не утверждение о покрытии всех возможных исключений сервиса. Количество проверок с учётом параметризации приведено по классам в §1.1: один сценарий может обращаться к нескольким эндпоинтам, поэтому эти числа не суммируются повторно по операциям.

| Эндпоинт | Проверяемые статус-коды | Классы проверок | Статус покрытия |
|---|---|---|---|
| `GET /health` Gateway | 200, 503 | `DashboardAndHealthApiTest`, `FaultApiTest` | Основной ответ подтверждён; degraded входит в отдельную fault-проверку |
| `POST /api/cards` | 201, 400 | `CardsApiTest` | Создание и 14 невалидных наборов; неизвестный BIN и исчерпание генерации PAN не покрыты полностью |
| `POST /api/cards/generate` | 201, 400 | `CardsApiTest` | Генерация 1/2 карт, уникальность PAN, недопустимый count и пустой bins |
| `GET /api/cards/{pan}` | 200, 400, 404 | `CardsApiTest` | Поля карты, формат PAN, отсутствие карты, кэш |
| `GET /api/cards` | 200, 400, 413 | `CardsApiTest` | Фильтры, пустая страница, total, отрицательные границы пагинации; комбинации покрыты частично |
| `PATCH /api/cards/{pan}` | 200, 404, 500 | `CardsApiTest` | Четыре публичных статуса, лимиты, неизвестная карта, ошибочный PATCH DELETED; полная матрица DTO отсутствует |
| `DELETE /api/cards/{pan}` | 204, 404 | `CardsApiTest` | Пустое тело, недоступность удалённой карты, неизвестный PAN |
| `POST /api/cards/{pan}/reserve` | 200, 400, 402, 404, 409 | `ReservationsApiTest`, `CardsApiTest` | Списание, валидация, недостаток средств, повтор RRN |
| `POST /api/cards/{pan}/rollback` | 200, 404, 409 | `ReservationsApiTest`, `CardsApiTest` | Восстановление баланса и повторный откат; валидация тела покрыта частично |
| `POST /api/cards/bulk-update` | 200, 400 | `CardsApiTest` | Выбор собственных PAN и конфликт селекторов; BIN-вариант покрыт не полностью |
| `POST /api/transactions` | 200, 400, 429, 503 | `AuthorizationApiTest`, `TransactionValidationApiTest`, `FaultApiTest` | Авторизация, валидация, эффекты, rate limit; Switch-down нестабилен |
| `POST /api/internal/route` | 200, 400 | `AuthorizationApiTest`, `InternalValidationApiTest` | Успешная цепочка и некорректный JSON; общий аварийный 500 отдельно не покрыт |
| `POST /api/internal/authorize` | 200, 400, 403, 404, 422, 503, 500 | `AuthorizationApiTest`, `InternalValidationApiTest`, `FaultApiTest`, `TechnicalDeclinesApiTest` | Бизнес-исходы, DTO и отдельные технические отказы |
| `POST /api/internal/rollback` | 200, 400, 404, 409, 503 | `ReservationsApiTest`, `InternalValidationApiTest`, `TechnicalDeclinesApiTest` | Откат, обязательные поля, неизвестное резервирование и техническая ошибка |
| `POST /api/internal/log` | 201, 200, 400, 409, 500 | `LoggerApiTest`, `FaultApiTest` | Запись, повтор, конфликт, валидация и отказ запуска транзакции при недоступной БД; отдельная ветвь 503 не подтверждена |
| `GET /api/transactions/search` | 200, 400 | `SearchApiTest` | Фильтры, пагинация, даты, пустая выборка, pairwise; аварийные ветви покрыты не полностью |
| `GET /api/transactions/export` | 200, 400 | `SearchApiTest` | Содержимое CSV, заголовки, некорректный фильтр |
| `GET /api/dashboard/stats` | 200 | `DashboardAndHealthApiTest` | Согласованность счётчиков и неотрицательные агрегаты; аварийные ответы не покрыты |
| `GET /api/dashboard/recent` | 200, 400 | `DashboardAndHealthApiTest` | Размер результата и границы limit |
| `GET /api/dashboard/charts` | 200, 400 | `DashboardAndHealthApiTest` | hour/day, агрегация, ошибочные параметры и обратный интервал |
| `POST /api/simulator/terminal/run` | 200, 400 | `SimulatorApiTest` | Все сценарии и обязательность tps; аварийные ветви не исчерпаны |
| `POST /api/simulator/terminal/start-continuous` | 200, 400 | `SimulatorApiTest` | Запуск и невалидный tps; повторный запуск 422 не покрыт |
| `POST /api/simulator/terminal/stop` | 200 | `SimulatorApiTest` | Остановка и пустое тело |
| `POST /api/simulator/merchant/run` | 200, 400, 404 | `SimulatorApiTest` | Сценарии, MCC и отсутствие подходящих merchants; аварийные ветви не исчерпаны |
| `POST /api/simulator/merchant/fee` | 400, 404 | `SimulatorApiTest` | Ошибки входа и неизвестная транзакция; успешный 200 не покрыт |
| `GET /{switch,logger,terminal,merchant,cards}-docs` | 200 | `RoutesApiTest` | Пять маршрутов, наличие OpenAPI paths |
| `GET /api/bin/{bin}` напрямую | 200, 404, 500 | `BinLookupApiTest` | Пять известных BIN, неизвестный BIN и искусственная ошибка |
| `GET /api/bins` | direct 200, Gateway 404 | `RoutesApiTest` | Отсутствие публичного маршрута |
| `GET /api/simulator/merchants` | direct 200, Gateway 404 | `RoutesApiTest` | Отсутствие публичного маршрута |

## 2. Бизнес-отказы

Проверки различают HTTP-статус, доменный `responseCode` и `declineReason`. HTTP 200 на Gateway сам по себе не означает одобрение. Источники ожиданий — `DeclineOutcome`, `AuthServiceImpl`, `AuthControllerImpl`, `RouteService` и фабрики ответов общего модуля.

Все строки со статусом PASS имеют подтверждение в основном прогоне либо в соответствующей отдельной фазе §1.1.

| Исход | Код | Причина | Путь достижения | Подготовка данных | Статус |
|---|---|---|---|---|---|
| Карта отсутствует | 14 | `CARD_NOT_FOUND` | Известный BIN, отсутствующий PAN | Новый PAN без создания карты; Gateway и прямой Authorization | PASS |
| Маршрут отсутствует | 14 | `CARD_NOT_FOUND` | Неизвестный BIN | PAN с BIN 999999 | PASS |
| Карта заблокирована | 05 | `CARD_BLOCKED` | Состояние BLOCKED | Создание карты и PATCH через API | PASS |
| Карта заблокирована, альтернативный путь | 05 | `CARD_BLOCKED` | CMS возвращает HTTP 402 | HTTP-двойник CMS, настоящий Authorization | PASS, `technical-stub` |
| Карта неактивна | 05 | `CARD_INACTIVE` | Состояние INACTIVE | Создание карты и PATCH | PASS |
| Карта просрочена по статусу | 54 | `CARD_EXPIRED` | Состояние EXPIRED | Создание карты и PATCH | PASS |
| Карта просрочена по дате запроса | 54 | `CARD_EXPIRED` | ACTIVE, transmissionDateTime позже срока карты | Новая активная карта и будущая дата запроса | PASS |
| Недостаточно средств | 51 | `INSUFFICIENT_FUNDS` | amount больше баланса | Баланс 100, суммы 99/100/101 | PASS |
| Превышен дневной лимит | 61 | `EXCEEDS_AMOUNT_LIMIT` | amount больше dailyLimit | Баланс достаточен, другой лимит выше суммы | PASS |
| Превышен месячный лимит | 61 | `EXCEEDS_AMOUNT_LIMIT` | amount больше monthlyLimit | Баланс достаточен, дневной лимит выше суммы | PASS |
| Превышен накопленный дневной лимит | 61 | `EXCEEDS_AMOUNT_LIMIT` | Две операции по 100 при лимите 150 | Собственная карта и два HTTP-запроса | PASS |
| CMS недоступен | 96 | `SERVICE_UNAVAILABLE` | Ошибка обращения к CMS | Выделенная фаза недоступности CMS | PASS |
| Ошибка резервирования | 96 | `RESERVATION_FAILED` | Неожиданный HTTP 418 reserve | HTTP-двойник CMS | PASS |
| Неизвестное состояние карты | 05 | `UNKNOWN_REASON` | CMS возвращает null status | HTTP-двойник CMS | PASS |
| Authorization недоступен | 05 | `Authorization service unavailable` | Отказ вызова из Switch | Выделенная фаза недоступности Authorization | PASS |
| Неудачная публикация | 96 | `System error` | Ошибка публикации после одобрения | Недоступный брокер, запрос через Gateway | PASS; баланс восстановлен, запись отсутствует в окне наблюдения |
| Резервирование не найдено | 14 | `TRANSACTION_NOT_FOUND` | Откат неизвестного RRN | Собственная карта и новый RRN | PASS |
| Повторный откат | 05 | `ALREADY_ROLLED_BACK` | Повтор rollback | reserve → rollback → rollback через HTTP | PASS |
| Ошибка отката | 96 | `ROLLBACK_FAILED` | Неожиданный HTTP 418 rollback CMS | HTTP-двойник CMS | PASS |
| БД Authorization недоступна | — | Доменная причина отсутствует | Ошибка открытия транзакции до входа в бизнес-метод | Доступный HTTP-двойник CMS, недоступный PostgreSQL | PASS для наблюдаемого Spring 500; `96 / DB_UNAVAILABLE` не подтверждён |

Альтернативные пути не отождествляются: EXPIRED — состояние карты, а будущая дата — свойство запроса к ACTIVE-карте; BLOCKED — значение поля, а HTTP 402 — ответ зависимости. Для неизвестного BIN отказ формирует Switch, для отсутствующего PAN известного BIN — Authorization. Денежные эффекты при одобрении и их отсутствие при отказе проверяются чтением баланса через HTTP CMS.

## 3. Валидация

В отрицательных сценариях изменяется одно поле или одно правило относительно корректной фабрики запроса. Не смешиваются независимые причины отказа. В проверках Gateway и Logger контролируются принадлежность ошибки сервису, поле и правило. В CMS и прямом Authorization зафиксированы ограничения диагностического тела ответа.

| Поле / операция | Правило | Классы входных данных | Границы | Количество проверок |
|---|---|---|---|---:|
| Gateway: обязательные поля | Поле должно быть задано; строки непустые | Пропуск, null, пустая и пробельная строка | Пустое / непустое | 40 |
| Gateway: PAN, currencyCode, MCC | Фиксированная длина | Короче / длиннее | L−1 / L / L+1 | 6 отрицательных |
| Gateway: MTI | Только 0100 | Другое значение, короткое, длинное | 3 / 4 / 5 символов | 3 |
| Gateway: PAN и MCC | Цифры | Буква при правильной длине | 16 / 4 символа | 2 |
| Gateway: amount | Строго положительное | Отрицательное / ноль / минимальное положительное | −1 / 0 / 1 | 2 отрицательных; amount=1 в 4 позитивных вызовах |
| Gateway: JSON | Читаемое тело запроса | Пустое, оборванное, массив, null, неверный тип | — | 5 |
| Gateway: transmissionDateTime | Корректная дата | Неразбираемый текст, невозможный месяц | — | 2 |
| terminalType | По спецификации POS / ATM / ECOM, поле необязательно | Три допустимых, пропуск, UNKNOWN, pos, пустая строка | — | 7; последние 3 фиксируют нарушение домена |
| STAN / processingCode | Внутренняя длина 6 | Длина 5 и 7 | 5 / 6 / 7 | 4; фактически отказ Switch, не Gateway 400 |
| terminalId / merchantId | Длины 8 / 15 | Короче и длиннее | 7 / 8 / 9; 14 / 15 / 16 | 4; проверяется фактическая нормализация |
| Internal Authorization DTO | NotBlank, ExactSize, NotNull, amount ≥ 0 | null, пустое, пробелы, ошибочная длина, отрицательная сумма | L−1 / L+1, −1 | 49 |
| Internal rollback | Обязательность pan, rrn, amount | По одному отсутствующему полю | — | 3 |
| CreateCard | BIN, имя, валюта, неотрицательные лимиты | null, пустое, регистр, алфавит, неверная длина, минус | BIN 5/6/7; валюта 2/3/4; лимиты −1/0/1 | 14 отрицательных + 3 позитивных набора лимитов |
| GenerateCards | count 1..10000, непустой bins | −1, 0, 1, 2, 10001, пустой список | 0 / 1, 10000 / 10001 | 6 |
| PAN в пути чтения карты | 16 цифр | 15/17 символов, буква при длине 16 | 15 / 16 / 17 | 3 |
| ReserveRequest | amount > 0, RRN из 12 цифр | Ноль, минус, короткий, длинный, буквенный RRN | −1 / 0; 11 / 12 / 13 | 5 отрицательных |
| Logger: обязательность | NotNull / NotBlank | null, пустое, пробельное | — | 32 |
| Logger: максимальные длины | Ограничения строковых полей | Превышение каждой длины | L+1 | 9 |
| Logger: цифровые поля | Фиксированная длина и цифры | L−1, L+1, буквы | STAN 6, PAN 16, processingCode 6, currency 3, MCC 4 | 15 |
| Logger: числа | amount > 0, fee/time ≥ 0 | amount −1/0, fee/time −1 | −1 / 0 / 1 | 4 отрицательных |
| Logger: десериализация | Корректные JSON, UUID, enum | Оборванный JSON, массив, неверные UUID/status | — | 4 |
| Search: параметры | limit 1..500, offset ≥ 0, status/date корректны | Допустимые границы, числа вне диапазона, текст, неверная дата/enum | 0 / 1 / 500 / 501 | 5 позитивных границ + 8 отрицательных наборов |
| Search: диапазон дат | from ≤ to, включён весь конечный день | Прямой / обратный диапазон, следующая полночь | UTC-границы дня | 2 отдельных теста |
| Cards list | limit 1..10000, offset ≥ 0 | limit 0/−1/10001, offset −1 | 0 / 1 / 10000 / 10001 | 4 отрицательных |
| Recent | limit 1..500 | Допустимые / вне диапазона | −1 / 0 / 1 / 20 / 500 / 501 | 6 |
| Charts | hour/day, корректные даты, from ≤ to | Два допустимых bucket, неверный bucket/даты, обратный интервал | Час / день | 6 |

## 4. Расхождения контракта и реализации

Для явно описанных публичных полей нормативным источником является [`docs/api-spec.md`](../api-spec.md). Контроллеры и DTO уточняют неописанные внутренние операции, но не отменяют противоречия публичной спецификации.

| Декларировано | Наблюдается / зафиксировано | Источник декларации и реализации | Классификация и значимость |
|---|---|---|---|
| Ответ авторизации имеет MTI 0110 | Ответы Authorization имеют 0100; отказы, сформированные Switch, — 0110 | `api-spec.md`, `AuthorizationResponse`, `Checks`, `AuthorizationApiTest` | Дефект формата ответа; высокий: потребитель получает разные типы сообщения |
| expiryDate карты — MMYY, 4 символа | YYYY-MM, разбираемый как YearMonth | `api-spec.md`, `CardModel`, `CardsApiTest` | Дефект wire-формата; значим для десериализации клиента |
| Фиксированные длины запроса соблюдаются на входе | STAN/processingCode длиной 5/7 доходят до внутреннего отказа; terminalId/merchantId дополняются или обрезаются | `api-spec.md`, Gateway validator, Switch normalizer, `TransactionValidationApiTest` | Дефект ранней валидации; высокий для сохранности идентификаторов |
| terminalType ограничен POS/ATM/ECOM | UNKNOWN, pos и пустая строка принимаются и сохраняются | `api-spec.md`, `AuthorizationRequest`, `TransactionValidationApiTest` | Дефект проверки домена; средний |
| Terminal run описан через count/scenario | Без tps DTO возвращает 400 | `api-spec.md`, `TerminalRunRequest`, `SimulatorApiTest` | Неполная спецификация обязательных полей; несовместимость клиента |
| Ошибка валидации позволяет определить поле и правило | CMS отдаёт сообщение ограничения без имени поля; прямой Authorization — стандартный Spring 400 без полевой диагностики | Условие практики, обработчики CMS и Authorization, соответствующие validation-тесты | Диагностический дефект; неоднозначность причины ошибки |
| Неверное значение enum — ошибка клиента | PATCH status=DELETED возвращает 500; карта остаётся ACTIVE | `CardsApiTest`, публичный DTO статуса, CMS advice | Дефект классификации ошибки; средний |
| Список карт описывает ошибку пагинации 400 | limit=10001 возвращает 413 | Swagger `CardController`, `TooLargeLimitException`, `CardsApiTest` | Дефект документации статусов |
| Создание карты допускает конфликт PAN 409 | PAN генерируется сервером с повторами; исчерпание попыток обрабатывается как 400 | `api-spec.md`, `CardServiceImpl`, обработчик `OutOfRetriesException` | Расхождение по исходникам; экспериментально не подтверждено, детерминированный внешний сценарий отсутствует |
| Внутренний authorize в кратком описании возвращает 200 | Бизнес-исходы используют также 400/403/404/422/503 | `api-spec.md`, `AuthControllerImpl`, авторизационные тесты | Неполное описание внутреннего контракта |
| issuerId заполняется Switch, amount на публичном входе > 0 | Прямой Authorization требует issuerId, общий DTO допускает amount=0 | `api-spec.md`, Gateway validator, `AuthorizationRequest` | Различие предусловий слоёв; известное ограничение внутренних вызовов |
| Swagger rollback указывает 500 | ROLLBACK_FAILED возвращается как 503 | Аннотации `AuthControllerImpl`, `TechnicalDeclinesApiTest` | Дефект документации |
| Недоступность БД имеет специальный технический ответ | Logger: общий 500 с retryAfterMs="0"; Authorization: Spring 500 без доменного responseCode | Обработчики ошибок, `FaultApiTest`, `TechnicalDeclinesApiTest` | Дефект обработки отказов: ошибка старта транзакции обходит специальные ветви |
| Недоступность Switch преобразуется Gateway в 503 | Строгое ожидание 503 имеет успешный отчёт и отчёты с падением; в тесте отмечен выход NoRouteToHostException как 500 | Gateway error handling, `FaultApiTest`, отчёты Switch-down | Нестабильная обработка транспортного отказа; высокий приоритет |
| Операции `/api/bins` и `/api/simulator/merchants` есть в контроллерах | Напрямую 200, через Gateway 404 | Контроллеры CMS/Merchant, Gateway routes, `RoutesApiTest` | Разрыв достижимости; не являются доступными публичными операциями текущего Gateway |
| Краткая спецификация Logger описывает сохранение 201 | Повтор даёт 200, конфликт данных — 409; изменение только createdAt не создаёт конфликт и не меняет исходную запись | `api-spec.md`, `TransactionMapper.matches`, `LoggerApiTest` | Неполный контракт повторной доставки; правило createdAt — известное поведение реализации |
| В Markdown перечислены базовые search/dashboard | Реализация дополнительно содержит export, charts, issuerId/mcc фильтры | `api-spec.md`, контроллеры Logger и Gateway routes | Отставание документации; дополнительные операции включены в набор |

Удаление карты отдельно проверено как DELETE 204 с пустым телом и последующий прямой GET 404. Это фактическое поведение, а не чтение карты с публичным статусом DELETED.

## 5. Обоснование достаточности

### 5.1. Классы данных и наблюдаемые эффекты

Набор покрывает основные независимые разбиения:

- **Авторизация:** существующая/отсутствующая карта, известный/неизвестный BIN, допустимое/запрещённое состояние, срок по состоянию и дате запроса, баланс и два вида лимитов. Для средств и лимитов представлены B−1/B/B+1, для накопленного лимита — последовательность операций.
- **Входные данные:** отсутствие/null/пустота/пробелы, корректный/некорректный алфавит, длины L−1/L/L+1, отрицательные/нулевые/положительные числа, неразбираемый JSON, UUID, enum и даты.
- **Повторная доставка:** новая запись 201; идентичные повторы 200 без дублирования; тот же UUID с изменением amount/pan/stan/merchantId/status/declineReason/rrn — 409 без перезаписи; другой UUID — отдельная запись; изменение только createdAt — возврат исходной записи.
- **Денежные эффекты:** одобрение списывает точную сумму; отказ сохраняет баланс; повтор reserve не списывает повторно; rollback восстанавливает исходный баланс; повтор rollback не зачисляет средства второй раз.
- **Поиск:** каждое условие проверяется на собственной несовпадающей записи. Проверены пустая выборка, total до пагинации, размер страницы, значения по умолчанию, диапазоны дат и CSV-экспорт.
- **Сквозная цепочка:** собственная транзакция Gateway становится доступна в HTTP-поиске по PAN/STAN. Это проверка наблюдаемой сохранности через API, а не прямой запрос к хранилищу.
- **Отсутствие эффекта:** отдельная проверка после отката требует пустого поиска на всём окне наблюдения; аналогичное условие есть для неудачной публикации.

Для комбинаций поиска используется `support/Pairwise.java`: девять двоичных факторов — наличие status/dateFrom/dateTo/merchantId/issuerId/mcc/declineReason, limit 1/2 и offset 0/1. В основном прогоне представлены 8 строк pairwise-матрицы. PAN остаётся якорем изоляции. Положительные и отвлекающие записи позволяют проверить именно фильтрацию, а не только успешный ответ.

### 5.2. Организация и обязательные приёмы

| Требование | Реализация |
|---|---|
| `given / when / then` | Визуальные блоки тестовых методов |
| Единая `RequestSpecification` | `support/Api.java`: адреса, JSON-заголовки, тайм-ауты |
| Группировка по эндпоинтам | Отдельные классы Cards, Authorization, Reservations, Logger, Search, Simulator и другие |
| Support-слой | `Data`, `Api`, `Checks`, `Pairwise`, `CardStub` |
| Параметризация минимум двух тестов | `@ValueSource`, `@CsvSource`, `@MethodSource` в нескольких классах |
| Уникальные данные и начальное состояние | Новые UUID/PAN/STAN/RRN, собственные карты, явные баланс/лимиты/статус |
| Подготовка через HTTP | Создание и изменение карт, сохранение транзакций и настройка HTTP-двойника через API; прямых JDBC/AMQP-операций тестов нет |
| Проверка тела | Бизнес-поля, сообщения ошибок, содержимое массивов; для 204 и Void проверяется пустое тело |
| Формат генерируемых значений | `matchesPattern` для PAN, RRN, authCode и идентификаторов |
| Необязательные значения | `nullValue()` и отдельная проверка наличия ключа в `Checks` |
| Композитные матчеры | `equalTo`, `oneOf`, `hasSize`, `greaterThanOrEqualTo`, `notNullValue` |
| GPath | `Api.eventuallyStored`: выбор собственной записи по STAN |
| JSON Schema | `Checks.approved`, `schemas/authorization-response.json`; схема отражает текущий ответ, не нормативный MTI 0110 |
| Заголовки | `X-Cache`, `Content-Type`, `Content-Disposition`, `Retry-After` |
| Принадлежность отказа | `serviceName`, специальные DTO Gateway, `path` стандартного Spring-ответа |
| Источники ожиданий | JavaDoc классов, комментарии проверок, раздел 4 отчёта |

Для появления записи установлен бюджет 10 секунд с опросом 200 мс. Отсутствие записи проверяется Awaitility через `during(3s)` с общим бюджетом 5 секунд и опросом 200 мс. Одиночная пустая выборка не считается достаточной. Фиксированных пауз в тестовом коде нет. Баланс читается напрямую из HTTP CMS, чтобы кэш Gateway не скрывал списание или откат.

### 5.3. Границы достаточности

Осознанно вне области:

- WebSocket `/ws/transactions` — не синхронный HTTP-контракт.
- Прямые PostgreSQL/RabbitMQ-проверки, транзакционные и брокерные гарантии — область модуля 6. Недоступность зависимостей здесь оценивается по HTTP-результату.
- Notification API и доставка уведомлений — не синхронная цепочка авторизации/логирования.
- Полный CRUD BIN-справочника CMS — не маршрутизируется Gateway; чтение списка включено для проверки достижимости.
- Actuator, Swagger UI и дублирование direct-health всех сервисов — инфраструктурные интерфейсы; явные OpenAPI-прокси Gateway покрыты.
- Генерация 10000 карт — объёмный сценарий вне базового короткого набора.

HTTP-двойник CMS используется только в технических сценариях настоящего Authorization и не считается сквозной проверкой CMS. Симуляторы самостоятельно выбирают карты; их проверки подтверждают ответы и счётчики API, но не полную изоляцию каждой внутренней транзакции. Проверка отсутствия эффекта ограничена трёхсекундным окном и не является бессрочной гарантией.

## 6. Доказательства работоспособности проверок

| Что сломать | Где поменять | Изменение | Какой тест поймает | Как упадёт |
|---|---|---|---|---|
| Валидация нулевой суммы | `services/gateway/src/main/java/com/processing/gateway/validation/TransactionRequestValidator.java:46` | В проверке `amount` заменить `<= 0` на `< 0` | `TransactionValidationApiTest.gatewayRejectsOneViolationWithFieldAndRule`, случай `amount = 0` | Ожидается HTTP 400 с `VALIDATION_ERROR` от Gateway и сообщением `amount … > 0`, но ноль уйдёт дальше по цепочке |
| Оплата на весь баланс | `services/authorization/src/main/java/com/processing/authorization/services/AuthServiceImpl.java:114` | В сравнении суммы с балансом заменить `> 0` на `>= 0` | `AuthorizationApiTest.fundsBoundary`, случай `100, APPROVED` | Проверка баланса: ожидается **0**, останется **100** — операция ошибочно отклонена |
| Возврат денег при откате | `services/card-management/src/main/java/com/processing/cardmanagement/models/Card.java:157` | Заменить `availableBalance.add(rollback.rollbackAmount())` на `availableBalance.subtract(rollback.rollbackAmount())` | `ReservationsApiTest.reserveThenRollbackRestoresExactlyTheInitialBalance` | Проверка `availableBalance` после rollback: ожидается **10000**, придёт **9800** |

## 7. Порядок запуска

### 7.1. Полный цикл одной командой

Из корня репозитория:

```bash
bash scripts/run-api-tests.sh
```

Требуются Java 21, Maven, Bash и Docker Compose 2.24.4+. Используется выделенный Compose-проект `smp-practice5`, основной Compose и [`infra/compose.api-tests.yaml`](../../infra/compose.api-tests.yaml). Скрипт поднимает стек, ожидает готовности (тайм-аут 240 секунд), запускает Maven и удаляет ресурсы своего проекта. Уже существующий одноимённый проект не принимается как тестовое окружение.

Три последовательных baseline-прогона без отключения сервисов:

```bash
bash scripts/run-api-tests.sh --repeats 3
```

PowerShell-вариант:

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/run-api-tests.ps1
```

Порты выделенного стека: Gateway 18080, CMS 18081, Switch 18082, Authorization 18083, Merchant 18084, Terminal 18085, Logger 18088, BIN 18096, Notification 18097. Соответствующие порты должны быть свободны.

### 7.2. Запуск на готовом стеке

Для обычного стека с адресами по умолчанию:

```powershell
mvn -B -f services/pom.xml -Papi-tests verify
```

Адреса переопределяются свойствами `api.gateway.url`, `api.cards.url`, `api.switch.url`, `api.auth.url`, `api.merchant.url`, `api.logger.url`, `api.bin.url`. Maven самостоятельно не поднимает контейнеры.

### 7.3. CI и отчёты

Автоматизация описана в [`.github/workflows/api-tests.yml`](../../.github/workflows/api-tests.yml): `push` и `pull_request` по путям сервисов и тестовой инфраструктуры, а также ручной `workflow_dispatch`. Окружение — Ubuntu и Temurin 21; команда — `bash scripts/run-api-tests.sh --repeats 3`; тайм-аут job — 45 минут. Surefire-отчёты и `target/run-artifacts` публикуются условием `always()`, в том числе при падении.

Обычный Maven сохраняет результаты в `services/api-tests/target/surefire-reports`. Скриптовый запуск — в `services/api-tests/target/run-artifacts/baseline-N/`; предыдущий каталог архивируется с датой. Сохраняются только XML/TXT-отчёты Surefire. Ошибка любого прогона сохраняет ненулевой код выхода, даже если следующий прогон успешен. Фактические результаты выше относятся к историческим каталогам `target/manual-run`, а не к ещё не подтверждённому прогону CI.
