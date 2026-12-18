# Сверка выгрузок переводов

Сервис сохраняет переводы из CSV и сверяет с ними следующую выгрузку. Он обнаруживает изменения отправителя, получателя, суммы, числа и порядка переводов. Смена переносов строк LF на CRLF не влияет на результат. Сам сервис деньги не переводит.

[Запуск](#запуск-через-rootless-podman) · [Демонстрация](#демонстрация-за-две-минуты) · [Настройки](#настройки) · [Тесты без GPU](#тесты-без-gpu) · [Тесты с GPU](#тесты-с-gpu)

**Автор:** Царин Георгий, ИВТ-Б23. Индивидуальный проект.

## Формат CSV и API

- `POST /api/batches` — загрузить CSV и получить номер пакета и корневой хеш дерева Меркла.
- `GET /api/batches/{id}` — посмотреть сохранённые переводы в исходном порядке и корневой хеш.
- `POST /api/batches/{id}/verify` — сверить второй CSV с сохранённым пакетом. Ответ — `{"matches":true}` или `{"matches":false}`. Исходный пакет не меняется.

В CSV нужен точный заголовок и от 1 до 1 000 000 переводов. Каждая строка содержит три целых числа от `1` до `9223372036854775807` без пробелов и кавычек. Сумма указана в минимальных единицах валюты. Пример: [transfers.csv](examples/transfers.csv).

```csv
sender_id,recipient_id,amount
1,2,500
2,3,200
1,3,100
```


### Загрузка пакета

`POST /api/batches` принимает CSV в теле запроса с `Content-Type: text/csv`, без `multipart`. При успехе ответ — `201 Created`, заголовок `Location: /api/batches/{id}` и JSON. Например, для CSV выше при ID 42:

```json
{"id":42,"rootHash":"7aa75363fe54b50102b7258b2322d898acdd4dd407d1e19fd3997718caaeb13d"}
```

При ошибке CSV ответ `400` содержит `lineNumber` (заголовок — строка 1) и `detail`. Если переводов больше 1 000 000, API возвращает `413`, если тип содержимого не `text/csv` — `415`. При недоступности `merkle-service` API возвращает `503`, при некорректном ответе — `502`. В этих случаях запись в БД не начинается.

### Просмотр пакета

`GET /api/batches/42` для загруженного выше пакета возвращает `200 OK` и JSON:

```json
{
  "id": 42,
  "rootHash": "7aa75363fe54b50102b7258b2322d898acdd4dd407d1e19fd3997718caaeb13d",
  "transfers": [
    {"senderId": 1, "recipientId": 2, "amount": 500},
    {"senderId": 2, "recipientId": 3, "amount": 200},
    {"senderId": 1, "recipientId": 3, "amount": 100}
  ]
}
```

Переводы идут в порядке CSV, включая повторы. Хеш читается из PostgreSQL без обращения к `merkle-service`. Если пакет не найден, API возвращает `404 Not Found`.

### Сверка пакета

`POST /api/batches/42/verify` принимает второй CSV с `Content-Type: text/csv`. Оба результата возвращаются с `200 OK`: `{"matches":true}` при совпадении числа переводов и корневого хеша, `{"matches":false}` при расхождении. Смена LF на CRLF не влияет на результат. Повтор последней строки примера даёт `false`, хотя корневой хеш не меняется.

Для сверки `batch-api` читает из `transfer_batch` только число переводов и хеш, затем возвращает соединение в пул до вызова `merkle-service`. Новый пакет не создаётся, исходный не изменяется. Неизвестный ID даёт `404`. Ошибки CSV и вычислительного сервиса обрабатываются так же, как при загрузке, а не как расхождение данных.


## Архитектура

```mermaid
flowchart TD
    client[Пользователь] -->|REST API| api[batch-api]
    api -->|HTTP| compute[merkle-service]
    api -->|JDBC| db[(PostgreSQL)]
```

**`batch-api`** (Java 25, Spring Boot MVC, Maven) разбирает CSV и одним HTTP-запросом передаёт все переводы в `merkle-service`. На каждый перевод приходится 24 байта: три 64-битных числа в порядке столбцов, старшим байтом вперёд.

**`merkle-service`** (C++20, SYCL, Boost.Beast, Bazel) параллельно вычисляет на GPU SHA-256 каждого перевода. Затем на каждом уровне дерева Меркла хеширует пары соседних хешей, пока не останется один — корень дерева. Если у последнего хеша на уровне нет пары, он образует пару с самим собой.

При сверке `batch-api` сравнивает и корень дерева, и число переводов. Это важно из-за дублирования последнего хеша: у пакетов `[A, B, C]` и `[A, B, C, C]` корень одинаковый, хотя в одном из них на перевод больше.

### Контракт `merkle-service`

- `POST /root`, `Content-Type: application/octet-stream`. Тело — `24 × N` байт, `N ≥ 1`. Переводы идут в порядке CSV без заголовка, разделителей и счётчика: `sender_id`, `recipient_id`, `amount` по 8 байт в big-endian.
- `200 OK`, `Content-Type: application/octet-stream`. Тело — ровно 32 байта корня. Если тело запроса пустое или его длина не кратна 24, сервис возвращает `400 Bad Request`.
- Внешний JSON `batch-api` содержит корень в виде строки из 64 строчных шестнадцатеричных цифр без `0x`, с сохранением ведущих нулей.

Тело больше 24 000 000 байт отклоняется с `413 Payload Too Large`, неверный тип содержимого — с `415 Unsupported Media Type`.

Для одного перевода корень равен SHA-256 его 24 байт. Для пары хешируется конкатенация двух двоичных хешей (64 байта), а не их текстовое представление.

В [общих примерах для Java и C++](test-vectors/merkle.tsv) `transfer_hex` — байты перевода, `leaf_sha256` — его хеш, `prefix_root_sha256` — корень от начала таблицы до текущей строки включительно. Первые три перевода соответствуют CSV выше, их корень — `7aa75363fe54b50102b7258b2322d898acdd4dd407d1e19fd3997718caaeb13d`.

### Хранение данных

При первой загрузке `batch-api` берёт соединение из пула только после получения корневого хеша. `JdbcBatchRepository` сохраняет пакет и все его строки в одной транзакции:

- в `transfer_batch` — ID пакета, время загрузки, число переводов и корневой хеш;
- в `batch_item` — ID пакета, номер строки и поля перевода. Повторяющиеся строки сохраняются.

Для пакетной вставки строк используются `PreparedStatement.addBatch()` и `executeBatch()`. При ошибке записи вся транзакция откатывается.

При запуске `batch-api` Flyway применяет [миграции](batch-api/src/main/resources/db/migration). Корень хранится в `bytea` (32 байта), позиции переводов нумеруются с 1 без учёта заголовка CSV.

## Запуск через rootless Podman

Команды рассчитаны на Bash в корне проекта на Linux. Выполняйте их без `sudo`. Для полного запуска нужны:

- JDK 25, Maven, Python 3 и rootless Podman с `pasta` (пакет `passt`). Проверено с Podman 5.4.2.
- [Bazelisk](https://github.com/bazelbuild/bazelisk) под именем `bazel`. При первом запуске он скачает версию Bazel из [`.bazelversion`](.bazelversion).
- Intel oneAPI DPC++ (`icpx`), GPU с драйвером SYCL и заголовки Boost 1.81+. В выводе `sycl-ls` должно быть устройство `gpu`. Если Boost установлен не в `/usr/include`, задайте `BOOST_INCLUDEDIR` — путь к каталогу, содержащему `boost/`.
- `curl` и `jq` для демонстрации. Без видеокарты можно [проверить Java API](#тесты-без-gpu).

**Терминал 1 — вычисления на хосте.** После сообщения `Listening on 127.0.0.1:8081` оставьте процесс работать.

```bash
source /opt/intel/oneapi/setvars.sh
sycl-ls
bazel build //merkle-service
./bazel-bin/merkle-service/merkle-service
```

Вместо отдельных команд сборки и запуска можно выполнить `bazel run //merkle-service`.

**Терминал 2 — API и PostgreSQL 18.** Соберите JAR и образ. Если уже выполнили `mvn -f batch-api/pom.xml verify`, начните с `podman build`: [Containerfile](batch-api/Containerfile) использует готовый JAR.

```bash
mvn -f batch-api/pom.xml clean package -DskipTests
podman build -t localhost/batch-api:local batch-api

podman secret exists batch-db || \
  python3 -c 'import json, secrets; print(json.dumps({"stringData": {"password": secrets.token_hex(32)}}))' | \
  podman secret create batch-db -

podman kube play --network=pasta:-T,8081 podman.yaml
curl -fs --retry 45 --retry-delay 1 --retry-all-errors -o /dev/null \
  -w 'API: HTTP %{http_code}\n' http://127.0.0.1:8080/actuator/prometheus
```

Дождитесь `API: HTTP 200`. Если API не запустился, проверьте `podman logs batch-api` и `podman logs batch-postgres`. [Манифест](podman.yaml) запускает оба контейнера в одном поде. Порт PostgreSQL на хост не публикуется.

Параметр `-T,8081` направляет соединения из пода на `127.0.0.1:8081` хоста. Поэтому `merkle-service` не нужно открывать для локальной сети. Если меняете `MERKLE_PORT`, укажите тот же порт в `-T` и в `MERKLE_BASE_URL` в манифесте.

## Демонстрация за две минуты

Продолжайте во втором терминале. `--data-binary` отправляет CSV без изменения переносов строк. Для запросов используйте ID из ответа, а не фиксированный номер пакета.

**1. Загрузите [исходный CSV](examples/transfers.csv) и прочитайте пакет.** В ответе на `GET` должны быть три перевода в исходном порядке и тот же `rootHash`, что при загрузке.

```bash
api=http://127.0.0.1:8080/api/batches
csv='Content-Type: text/csv'
created=$(curl -fsS -H "$csv" --data-binary @examples/transfers.csv "$api")
jq . <<< "$created"
id=$(jq -er '.id' <<< "$created")
curl -fsS "$api/$id" | jq .
```

**2. Сверьте две копии.** Первая команда заменяет LF на CRLF только при отправке. Во [втором файле](examples/changed.csv) меняется одна сумма: `500` → `501`. Ожидаемые ответы по порядку: `{"matches":true}` и `{"matches":false}`.

```bash
sed 's/$/\r/' examples/transfers.csv | \
  curl -fsS -H "$csv" --data-binary @- "$api/$id/verify" | jq -c .
curl -fsS -H "$csv" --data-binary @examples/changed.csv "$api/$id/verify" | jq -c .
```

**3. Остановите `merkle-service` нажатием `Ctrl+C` в первом терминале.** Во втором повторите сверку и чтение. Сверка вернёт `503`, а не `false`. Чтение вернёт `200` и исходную сумму `500` из PostgreSQL.

```bash
curl -sS -w '\nHTTP %{http_code}\n' -H "$csv" --data-binary @examples/transfers.csv "$api/$id/verify"
curl -sS -w '\nHTTP %{http_code}\n' "$api/$id"
```

**Остановка.** Выполните `podman kube down podman.yaml`. Чтобы продолжить с теми же данными, запустите `./bazel-bin/merkle-service/merkle-service` в первом терминале и `podman kube play --network=pasta:-T,8081 podman.yaml` во втором.

Не добавляйте `--force` к `kube down`: он удалит том `batch-pgdata` с данными PostgreSQL. Сохраните и секрет `batch-db`: изменение секрета не меняет пароль в уже созданной БД.

## Настройки

Переменные `MERKLE_HOST` и `MERKLE_PORT` задаются на хосте для `merkle-service`. Остальные читает [`batch-api`](batch-api/src/main/resources/application.properties): при запуске через Podman задавайте их в `env` контейнера `api` в [podman.yaml](podman.yaml).

| Переменные | По умолчанию | Назначение |
| --- | --- | --- |
| `MERKLE_HOST`, `MERKLE_PORT` | `127.0.0.1`, `8081` | Адрес сервера SYCL. При порте `0` свободный порт выбирает ОС. |
| `MERKLE_BASE_URL` | `http://127.0.0.1:8081` | Адрес для HTTP-клиента без `/root` |
| `MERKLE_CONNECT_TIMEOUT`, `MERKLE_RESPONSE_TIMEOUT` | `2s`, `10s` | Тайм-ауты подключения и ответа |
| `MERKLE_FAILURE_THRESHOLD`, `MERKLE_OPEN_DURATION` | `3`, `10s` | Число сбоев подряд и пауза до пробного запроса |
| `DB_URL` | `jdbc:postgresql://127.0.0.1:5432/batch` | JDBC-адрес PostgreSQL |
| `DB_USER`, `DB_PASSWORD` | `batch`, пустой пароль | В поде пароль берётся из секрета `batch-db` |
| `DB_POOL_SIZE`, `DB_MIN_IDLE` | `10`, `1` | Максимум соединений HikariCP и минимум свободных |
| `DB_CONNECTION_TIMEOUT_MS` | `3000` | Время ожидания соединения из пула в миллисекундах |

## Тесты без GPU

Для модульных и MVC-тестов достаточно JDK 25 и Maven: `mvn -f batch-api/pom.xml test`.

`verify` дополнительно проверяет миграции, откат транзакции и API на отдельном PostgreSQL 18 через Testcontainers. Вместо GPU используются заглушки. Рабочий под запускать не нужно, требуется только сокет rootless Podman:

```bash
systemctl --user start podman.socket
DOCKER_HOST="unix://${XDG_RUNTIME_DIR}/podman/podman.sock" TESTCONTAINERS_RYUK_DISABLED=true \
  mvn -f batch-api/pom.xml verify
```

## Тесты с GPU

В новом терминале запустите четыре теста: ядро SYCL, SHA-256, дерево Меркла и HTTP-контракт. Bazel сам соберёт `merkle-service` для HTTP-теста. Подключение к БД не требуется.

```bash
source /opt/intel/oneapi/setvars.sh
bazel test //merkle-service/... --nocache_test_results
```

`--nocache_test_results` заставляет Bazel заново выполнить тесты на GPU. Чтобы выбрать конкретный бэкенд из `sycl-ls`, задайте `ONEAPI_DEVICE_SELECTOR`, например `level_zero:gpu` или `opencl:gpu`.

В том же терминале запустите `BatchGpuE2E` отдельно от обычного `verify`:

```bash
systemctl --user start podman.socket
DOCKER_HOST="unix://${XDG_RUNTIME_DIR}/podman/podman.sock" TESTCONTAINERS_RYUK_DISABLED=true \
  mvn -f batch-api/pom.xml -Dit.test=BatchGpuE2E verify
```

Тест сам запускает и останавливает `batch-api`, `merkle-service` и тестовый PostgreSQL. Оба сервиса используют свободные порты на `127.0.0.1`. Для другой директории сборки передайте Maven `-Dmerkle.executable=/полный/путь/к/merkle-service`.

Для пакетов от 1 до 4 097 переводов тест сравнивает корень с расчётом на Java через `MessageDigest`, читает пакет по HTTP, сверяет исходный и изменённый CSV и повторно читает пакет. Отсутствие GPU или исполняемого файла считается ошибкой, а не пропуском теста.

## CI и публикация образа

[GitHub Actions](.github/workflows/batch-api.yml) запускает `clean verify` на Ubuntu с JDK 25 для pull request и тегов вида `v1.2.3`. Тесты используют HTTP-заглушку и настоящий PostgreSQL через rootless Podman, GPU не нужен. Если интеграционные тесты не запустились или были пропущены, проверка не проходит. Только для релизного тега после успешной проверки Podman собирает OCI-образ из проверенного JAR и публикует его в GitHub Container Registry, например `ghcr.io/crystarm/batch-api:v1.2.3`. Для публикации используется `GITHUB_TOKEN` с правом `packages: write` только в задаче `publish`.

## Метрики и отказоустойчивость

`GET /actuator/prometheus` отдаёт метрики Micrometer без ID пакетов в метках. Суффикс `_count` означает число завершённых операций, `_sum` — суммарное время в секундах.

- `batch_merkle_http_seconds` — HTTP-запрос и проверка ответа, без кодирования CSV и отказов открытого Circuit Breaker.
- `batch_db_write_seconds` — транзакция записи до `commit` или `rollback`, без ожидания соединения.

После первых двух шагов демонстрации на свежем экземпляре API счётчики покажут три HTTP-вызова и одну запись:

```bash
curl -fsS http://127.0.0.1:8080/actuator/prometheus | grep -E '^batch_(merkle_http|db_write)_seconds_count '
```

Загрузка и сверка используют общий Circuit Breaker в каждом экземпляре `batch-api`. После трёх сбоев подряд API по умолчанию на 10 секунд возвращает `503` без вызова `merkle-service`. Учитываются сетевые ошибки, тайм-ауты, `5xx` и некорректные ответы. После паузы проходит один пробный запрос. Успех сбрасывает счётчик, сбой запускает паузу заново. `GET` продолжает читать пакеты из БД.
