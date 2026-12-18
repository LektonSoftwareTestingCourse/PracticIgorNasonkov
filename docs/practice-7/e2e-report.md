# E2E-отчёт: СМП

## 1. Summary

| Всего сценариев | Пройдено (обычная сборка) | Упало (сборка с дефектами) | Оформлено баг-репортов |
|---|---|---|---|
| 5 | 5/5, без ошибок и пропусков | SC-002/003 выявили три дефекта в двух прогонах | 3 внесённых дефекта |

На обычной сборке проходят все пять сценариев, включая возврат и защиту от повторного зачисления.
Все три дефекта `practice-7-bugs` на обычных образах отсутствуют.

- Тесты: [`E2ETests.java`](../../services/e2e-tests/src/test/java/com/processing/e2e/E2ETests.java).
- Утилиты: [`E2EUtils.java`](../../services/e2e-tests/src/test/java/com/processing/e2e/E2EUtils.java).
- CI: [Practice Run](../../.github/workflows/practice-run.yml), job `e2e-tests`, push в main / PR в main и ручной `practice=7`.

### Доказательства

| Прогон | Результат |
|---|---|
| Обычная сборка, полный набор | 5 PASS / 0 FAIL / 0 ERROR / 0 SKIP; 34,79 с |
| Дефектная, SC-002 и SC-003, чистая БД | Оба сценария выявляют дефекты |
| Дефектная, SC-002 и SC-003, повтор со своими новыми картами | Оба сценария повторно выявляют дефекты |
| Проверка SC-002 и SC-003 после восстановления обычных образов | Оба сценария PASS |

Сокращённый вывод Surefire успешного прогона:

```text
Tests run: 5, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 34.79 s
```

Доказательства приведены непосредственно в отчёте: сокращённые HTTP-ответы и значения
из read-only снимков `cards`, `limit_usage`, `reservations`, `reservation_rollbacks`,
`transactions`, `card_notifications`. Опущены технические поля ID и временные метки.
Пустые массивы означают отсутствие строк по PAN. Уведомления проверяются в таблице
Notification Service, куда consumer сохраняет сообщения RabbitMQ.

Пример успешного возврата на обычной сборке, PAN `4000003865934141`, сумма `1500`:

```json
{"httpStatus":200,"rrn":"635200001001","responseCode":"00","status":"APPROVED"}
```

Повтор с теми же PAN/RRN/суммой:

```json
{"httpStatus":409,"rrn":"635200001001","responseCode":"05","status":"DECLINED","declineReason":"ALREADY_ROLLED_BACK"}
```

Баланс после возврата и повтора — `10000`; запись возврата одна, доставлено одно
`CardServiceRollbackEvent`. Повторное зачисление отсутствует.

В SC-003 проверки состояния и доставки в Logger выполняются независимо через `assertAll`.
Оба нарушения отражены в результате проверки дефектной сборки.

## 2. Сценарии

Все суммы в минимальных единицах валюты. Карты создаются внутри сценариев через Gateway
`POST /api/cards`, BIN `400000`, валюта `643`. Каждый запрос покупки имеет новый STAN и terminalId.
Общих карт из `init.sql` нет; выполнение последовательное, ожидания — Awaitility, без `Thread.sleep`.
Чтение карты через Gateway использует уникальный query-параметр, чтобы не проверить устаревший cache.

| ID / метод | Шаги и три звена проверки | Обычная сборка | Bugs / повтор | Контроль на обычной сборке |
|---|---|---|-------------|---|
| SC-001 `approvedPurchase` | Карта 10000/50000/500000, покупка 1500. Ответ APPROVED/00, RRN/authCode; API/БД balance=8500, usage=1500, один резерв; Logger и reserve notification | PASS | PASS / PASS | PASS |
| SC-002 `insufficientFunds` | Карта 1000/50000/500000, покупка 1500. Ответ DECLINED/51 без RRN/authCode; balance/usage/резервы не меняются; отказ в Logger, денежных уведомлений нет | PASS | FAIL / FAIL | PASS |
| SC-003 `limitExceeded` | Карта 10000/2000/20000, покупка 1500, затем 1000. Второй ответ DECLINED/61; balance=8500, usage=1500, только первый резерв; обе операции в Logger, только первое reserve event | PASS | FAIL / FAIL | PASS |
| SC-004 `reversalIsIdempotent` | Покупка 1500 через Gateway; проверка ответа, баланса 8500, Logger и reserve event. Затем POST Authorization /api/internal/rollback с PAN, исходным RRN и amount=1500: APPROVED/00, balance=10000, одна запись возврата и rollback event. Повтор того же запроса: HTTP 409, DECLINED/05/ALREADY_ROLLED_BACK, прежние баланс, usage, число резервов, возвратов и уведомлений | PASS | PASS / PASS | PASS |
| SC-005 `authorizationUnavailable` | Новая карта; остановить Authorization, покупка 1500. Ожидается штатный DECLINED/05, деньги/usage/резервы не меняются, отказ в Logger, денежных событий нет. В finally запустить Authorization и дождаться готовности | PASS | PASS / PASS | PASS |

SC-005 проверяет недоступность Authorization: код `05` соответствует
`AuthorizationResponse.authUnavailable`. Параметры Bin Lookup `?fail=`/`?delay=` не используются.
Rollback вызывается напрямую в Authorization; публичный Gateway используется для исходной покупки.
Rollback не публикует отдельную транзакцию в Logger: асинхронный след возврата проверяется
по `CardServiceRollbackEvent` в Notification Service, а покупка — по Logger и reserve event.

## 3. Прогон против сборки с дефектами

### Порядок воспроизведения

Команды из корня репозитория. `down -v` удаляет данные стека; использовать выделенное окружение.
Для стандартного прогона нужен JDK 21 и настройки `.env` из `.env.example`.

```powershell
docker compose build
docker compose up -d --no-build --wait --wait-timeout 300
mvn -B -f services/pom.xml -Pe2e-tests '-De2e.evidence=../../docs/practice-7/evidence/baseline' test
# Сохранить target/surefire-reports и логи перед следующим прогоном.
docker compose down -v
docker compose -f docker-compose.yaml -f docker-compose.practice-7-bugs.yml pull authorization card-management switch
docker compose -f docker-compose.yaml -f docker-compose.practice-7-bugs.yml up -d --no-build --wait --wait-timeout 300
mvn -B -f services/pom.xml -Pe2e-tests '-De2e.evidence=../../docs/practice-7/evidence/bugs' test
mvn -B -f services/pom.xml -Pe2e-tests '-De2e.evidence=../../docs/practice-7/evidence/bugs-repeat' test
docker compose -f docker-compose.yaml -f docker-compose.practice-7-bugs.yml down -v
docker compose up -d --no-build --wait --wait-timeout 300
mvn -B -f services/pom.xml -Pe2e-tests '-De2e.evidence=../../docs/practice-7/evidence/restored' test
```

На локальном JDK 26 к Maven-командам добавлены `'-Djacoco.skip=true' '-DargLine='`.
Текстовые Surefire-результаты сохранены вместе с доказательствами.
Для проверки дефектной сборки и восстановления также сохранены
`docker compose logs --no-color --timestamps` и данные об образах.
Первый старт был на новой БД: до начала работы контейнеров стека и volume `smp_pg_data` не было.

Идентификаторы официальных образов `ghcr.io/lektonsoftwaretestingcourse/`:

| Образ | Digest |
|---|---|
| `smp-authorization:practice-7-bugs` | `sha256:0f569d7b88c23f0de1e5e128e0fa2c4579236ec1d5dcb37ccf5a240539608ee7` |
| `smp-card-management:practice-7-bugs` | `sha256:a22cc4c6e063a25f74d5d86d1af0d2480faec78ff30929d77938332f6e4755b1` |
| `smp-switch:practice-7-bugs` | `sha256:522c18f95c688616753593030153753d955a0cde92ecbfd7c550140ce8a7a9ff` |

Обычные образы собраны из текущих исходников. После завершения обычная сборка оставлена
запущенной; все 12 контейнеров имеют статус `healthy`.

Команда итогового успешного прогона:

```powershell
mvn -B -f services/pom.xml -Pe2e-tests '-Djacoco.skip=true' '-DargLine=' '-De2e.evidence=../../docs/practice-7/evidence/rollback-run' test
```

| Проверка | Сценарий | Звено | Ожидали | Получили |
|---|---|---|---|---|
| Отказ без списания | SC-002 | Данные / уведомления | 51, balance=1000, usage=0, без резерва | 51, balance=-500, usage=1500, резерв 1500 и reserve event; BR-001 |
| Неизменность лимитов | SC-003 | Данные | usage=1500 после отказа 61 | оба usage=2500, balance=8500; BR-002 |
| Доставка отказа | SC-003 | Асинхронный след | Logger содержит покупку и отказ 61 | Logger содержит только покупку; BR-003 |

## 4. Баг-репорты

### BR-001: При отказе 51 покупка списывает деньги вместо сохранения баланса

1. **ID:** BR-001. Официальная `practice-7-bugs`; воспроизведено 2/2, baseline и restored — PASS.
2. **Заголовок:** Authorization/Card Management при недостатке средств должны отказать без резерва,
   но при ответе `51` создают резерв и отрицательный баланс.
3. **Шаги воспроизведения:**
   - Поднять дефектную сборку на чистой БД по разделу 3.
   - `POST /api/cards`: `{"bin":"400000","cardholderName":"E TWO E TEST","currencyCode":"643",
     "initialBalance":1000,"dailyLimit":50000,"monthlyLimit":500000}`. Взять созданный PAN.
   - `POST /api/transactions`: `mti=0100`, PAN, `amount=1500`, `processingCode=000000`, `currencyCode=643`,
     текущий ISO `transmissionDateTime`, новый STAN из 6 цифр, terminalId из 8 символов, `terminalType=POS`,
     `merchantId=MERCH0000000001`, `mcc=5411`, `acquirerId=ACQ001`, `issuerId=ISS001`.
   - Проверить баланс, usage, резервы и асинхронный след по PAN; автотест `insufficientFunds`.
4. **Ожидаемый результат:** HTTP 200, `DECLINED/51`, RRN/authCode отсутствуют; balance=1000,
   usage=0, резервов/rollback нет; Logger содержит отказ, денежных уведомлений нет.
5. **Фактический результат:** ответ `DECLINED/51/INSUFFICIENT_FUNDS`, но balance=**-500**,
   daily/monthly usage=**1500**, создан `RESERVED` на 1500 с RRN `635100000000`;
   rollback отсутствует. Logger хранит отказ без RRN, Notification Service — reserve event на 1500.
   Первый PAN `4000008044046287`, STAN `528800`, terminalId `973C5119`.
   **Доказательства — HTTP 200, тело ответа:**

   ```json
   {"stan":"528800","status":"DECLINED","responseCode":"51","rrn":null,"authCode":null,"declineReason":"INSUFFICIENT_FUNDS"}
   ```

   **Снимок БД и асинхронного следа по PAN `4000008044046287`:**

   ```json
   {
     "cards":{"available_balance":-500},
     "limit_usage":{"daily_amount":1500,"monthly_amount":1500},
     "reservations":[{"rrn":"635100000000","reservation_amount":1500,"status":"RESERVED"}],
     "reservation_rollbacks":[],
     "transactions":[{"stan":"528800","status":"DECLINED","decline_reason":"INSUFFICIENT_FUNDS","rrn":null}],
     "card_notifications":[{"event_type":"CardServiceReserveEvent","payload":{"pan":"4000008044046287","rrn":"635100000000","amount":1500}}]
   }
   ```

   В повторе на PAN `4000002724708381`: balance=`-500`, оба usage=`1500`, один резерв
   и одно уведомление. На обычной сборке: balance=`1000`, usage=`0`, резервов и денежных уведомлений нет.
6. **Severity:** Critical — списание при отказе, отрицательный остаток.
7. **Priority:** High — нарушение финансовой целостности, требуется исправить до выпуска.
8. **Связанное требование / сценарий:** practice-07.md, часть А, обязательный сценарий 2:
   «код 51, баланс не изменился, резерв не создан»; **SC-002**, данные и асинхронный след.

### BR-002: Отказ 61 увеличивает счётчики лимитов вместо сохранения прежних значений

1. **ID:** BR-002. Официальная `practice-7-bugs`; воспроизведено 2/2, baseline/restored — PASS.
2. **Заголовок:** Authorization при превышении накопленного лимита должен сохранить usage,
   но прибавляет сумму отклонённой покупки.
3. **Шаги воспроизведения:**
   - Создать через `POST /api/cards` карту balance=10000, dailyLimit=2000, monthlyLimit=20000;
     остальные поля как в BR-001.
   - Через `POST /api/transactions` выполнить покупку 1500 с полями BR-001 и новыми идентификаторами.
     Убедиться в APPROVED/00, balance=8500 и usage=1500.
   - Отправить покупку **1000** на ту же карту с новым STAN/terminalId.
   - Прочитать `limit_usage` по PAN; автотест `limitExceeded`.
4. **Ожидаемый результат:** вторая операция DECLINED/61, balance=8500,
   daily_amount=monthly_amount=**1500**, только первый резерв/его событие.
5. **Фактический результат:** ответ HTTP 200 DECLINED/61/EXCEEDS_AMOUNT_LIMIT, balance=8500,
   но daily_amount=monthly_amount=**2500**. Резерв только первый, на 1500; rollback нет;
   notification только от первой покупки. Logger второй операции отсутствует — отдельный BR-003.
   Первый PAN `4000002801131705`, STAN покупки `975529`, отказа `672315`, terminalId отказа `3A0E1C73`.
   **Доказательства — HTTP 200, тело ответа второй покупки:**

   ```json
   {"stan":"672315","status":"DECLINED","responseCode":"61","rrn":null,"authCode":null,"declineReason":"EXCEEDS_AMOUNT_LIMIT"}
   ```

   **Снимок БД по PAN `4000002801131705`:**

   ```json
   {
     "cards":{"available_balance":8500},
     "limit_usage":{"daily_amount":2500,"monthly_amount":2500},
     "reservations":[{"rrn":"635100000002","reservation_amount":1500,"status":"RESERVED"}],
     "reservation_rollbacks":[],
     "card_notifications":[{"event_type":"CardServiceReserveEvent","payload":{"rrn":"635100000002","amount":1500}}]
   }
   ```

   В повторе на PAN `4000009768030119` оба usage также равны `2500` вместо `1500`.
   На обычной сборке после тех же операций: balance=`8500`, оба usage=`1500`, один резерв на `1500`.
6. **Severity:** Major — отклонённая операция расходует лимит, блокируя следующие допустимые покупки.
7. **Priority:** High — неверный учёт лимитов при штатном отказе.
8. **Связанное требование / сценарий:** practice-07.md, часть А, обязательный сценарий 3:
   «код 61, баланс и счётчики лимитов не изменились»; **SC-003**, звено «данные».

### BR-003: Отказ 61 не доставляется в Logger вместо сохранения аудиторской записи

1. **ID:** BR-003. Официальная `practice-7-bugs`; воспроизведено 2/2, baseline/restored — PASS.
2. **Заголовок:** Switch/Transaction Logger при отказе по лимиту должны сохранить транзакцию,
   но клиентский ответ 61 отсутствует в асинхронном журнале.
3. **Шаги воспроизведения:**
   - Выполнить шаги BR-002 на новой карте: успешная покупка 1500, затем отказ на 1000.
   - `GET /api/transactions/search?pan=<PAN>`, сопоставить STAN/terminalId второй операции.
   - Через Awaitility ждать запись до 15 секунд; проверить `transactions` по PAN/STAN/terminalId.
     Автотест `limitExceeded`, проверка `awaitTrace`.
4. **Ожидаемый результат:** две строки Logger: APPROVED и DECLINED/EXCEEDS_AMOUNT_LIMIT;
   у отказа сумма 1000, исходные PAN/STAN/terminalId, RRN/authCode отсутствуют.
5. **Фактический результат:** API и таблица `transactions` содержат **только APPROVED**;
   отказ STAN `672315`, terminalId `3A0E1C73`, PAN `4000002801131705` не найден за 15 секунд.
   В повторе отсутствует отказ STAN `125372` для PAN `4000009768030119`.
   Поздняя SQL-проверка после полного повторного набора также не находит оба отказа.
   Деньги: balance=8500, один резерв; usage=2500 (отдельный BR-002), уведомление только о первом резерве.
   **Доказательства — ответ покупки HTTP 200:**

   ```json
   {"stan":"672315","status":"DECLINED","responseCode":"61","declineReason":"EXCEEDS_AMOUNT_LIMIT","rrn":null,"authCode":null}
   ```

   **GET `/api/transactions/search?pan=4000002801131705`, HTTP 200, тело после ожидания:**

   ```json
   {"total":1,"transactions":[{"stan":"975529","terminalId":"5AE7BC85","status":"APPROVED","amount":1500,"rrn":"635100000002"}]}
   ```

   **БД:** `COUNT(*) FROM transactions WHERE pan='4000002801131705' AND stan='672315'
   AND terminal_id='3A0E1C73'` → `0`. Для повторного отказа PAN `4000009768030119`,
   STAN `125372` запись также отсутствует. Поздняя SQL-проверка после повторного набора
   не обнаружила ни одного из этих отказов.

   **Контроль на обычной сборке**, PAN `4000003278172735`:

   ```json
   {"transactions":[{"stan":"081044","status":"APPROVED","amount":1500},{"stan":"366671","status":"DECLINED","decline_reason":"EXCEEDS_AMOUNT_LIMIT","amount":1000}]}
   ```
6. **Severity:** Major — потеря аудиторского следа клиентской финансовой операции.
7. **Priority:** High — требуется для расследований и согласованности ответа с журналом.
8. **Связанное требование / сценарий:** practice-07.md, часть А: каждый сценарий проверяет
   асинхронный след в Logger; **SC-003**, звено «асинхронный след». Независим от ошибки счётчиков BR-002.

## 5. Итог и оставшиеся ограничения

- Три внесённых дефекта воспроизведены дважды, оформлены по восьми полям и снабжены доказательствами.
- Обычные образы восстановлены; полный набор проходит: **5 PASS, 0 ошибок, 0 пропусков**.
- Итоговый результат подтверждён локальным прогоном; требуется запустить Actions и приложить ссылку на CI-run.
- Issue в эталонном репозитории не создавался; это отдельный шаг сдачи после публикации ветки и CI.
