# ТЗ на сервис сверки выгрузок переводов

## Описание проекта

Веб-сервис позволяет сохранить CSV с переводами и позже сверить с ним другую выгрузку. Проверяются отправители, получатели, суммы и порядок переводов. Сам сервис деньги не переводит.

## Основная функциональность

- `POST /api/batches` — загрузить CSV и получить номер пакета и корневой хеш дерева Меркла.
- `GET /api/batches/{id}` — посмотреть сохранённые переводы в исходном порядке и корневой хеш.
- `POST /api/batches/{id}/verify` — сверить второй CSV с сохранённым пакетом. Ответ — `{"matches":true}` или `{"matches":false}`. Исходный пакет не меняется.

В CSV должны быть заголовок и хотя бы один перевод. Идентификаторы и сумма в минимальных единицах валюты — положительные целые числа.

```csv
sender_id,recipient_id,amount
1,2,500
2,3,200
1,3,100
```

Если заменить `500` на `501`, добавить перевод или поменять местами две разные строки, проверка покажет расхождение. Если заменить только переносы строк LF на CRLF, данные совпадут.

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

## Состав участников

Царин Георгий, ИВТ-Б23. Проект выполняю самостоятельно.

## Архитектура

```mermaid
flowchart TD
    client[Пользователь] -->|REST API| api[batch-api]
    api -->|HTTP| compute[merkle-service]
    api -->|JDBC| db[(PostgreSQL)]
```

**`batch-api`** — основной сервис. Он разбирает CSV и одним HTTP-запросом передаёт все переводы в `merkle-service`. На каждый перевод приходится 24 байта: три 64-битных числа в порядке столбцов, старшим байтом вперёд.

**`merkle-service`** параллельно вычисляет на GPU SHA-256 каждого перевода. Затем на каждом уровне дерева Меркла хеширует пары соседних хешей, пока не останется один — корень дерева. Если у последнего хеша на уровне нет пары, он образует пару с самим собой.

При сверке `batch-api` сравнивает и корень дерева, и число переводов. Это важно из-за дублирования последнего хеша: у пакетов `[A, B, C]` и `[A, B, C, C]` корень одинаковый, хотя в одном из них на перевод больше.

### Контракт `merkle-service`

- `POST /root`, `Content-Type: application/octet-stream`. Тело — `24 × N` байт, `N ≥ 1`. Переводы идут в порядке CSV без заголовка, разделителей и счётчика: `sender_id`, `recipient_id`, `amount` по 8 байт в big-endian.
- `200 OK`, `Content-Type: application/octet-stream`. Тело — ровно 32 байта корня. Если тело запроса пустое или его длина не кратна 24, сервис возвращает `400 Bad Request`.
- Внешний JSON `batch-api` содержит корень в виде строки из 64 строчных шестнадцатеричных цифр без `0x`, с сохранением ведущих нулей.

По умолчанию `merkle-service` слушает `127.0.0.1:8081`. IP-адрес и порт задаются переменными окружения `MERKLE_HOST` и `MERKLE_PORT`. При `MERKLE_PORT=0` система выбирает свободный порт, сервис выводит адрес при запуске. Пакеты больше 1 000 000 переводов (24 000 000 байт) отклоняются с `413 Payload Too Large`.

В `batch-api` переменная `MERKLE_BASE_URL` задаёт адрес сервиса без `/root` (по умолчанию `http://127.0.0.1:8081`). Тайм-аут подключения `MERKLE_CONNECT_TIMEOUT` по умолчанию равен `2s`, тайм-аут ожидания ответа `MERKLE_RESPONSE_TIMEOUT` — `10s`.

Для одного перевода корень равен SHA-256 его 24 байт. Для пары хешируется конкатенация двух двоичных хешей (64 байта), а не их текстовое представление.

В [общих примерах для Java и C++](test-vectors/merkle.tsv) `transfer_hex` — байты перевода, `leaf_sha256` — его хеш, `prefix_root_sha256` — корень от начала таблицы до текущей строки включительно. Первые три перевода соответствуют CSV выше, их корень — `7aa75363fe54b50102b7258b2322d898acdd4dd407d1e19fd3997718caaeb13d`.

### Хранение данных

При первой загрузке `batch-api` берёт соединение из пула только после получения корневого хеша. `JdbcBatchRepository` сохраняет пакет и все его строки в одной транзакции:

- в `transfer_batch` — ID пакета, время загрузки, число переводов и корневой хеш;
- в `batch_item` — ID пакета, номер строки и поля перевода. Повторяющиеся строки сохраняются.

Для пакетной вставки строк используются `PreparedStatement.addBatch()` и `executeBatch()`. При ошибке записи вся транзакция откатывается.

При запуске `batch-api` Flyway применяет [миграции](batch-api/src/main/resources/db/migration). Корень хранится в `bytea` (32 байта), позиции переводов нумеруются с 1 без учёта заголовка CSV.

Подключение к PostgreSQL: `DB_URL` (по умолчанию `jdbc:postgresql://127.0.0.1:5432/batch`), `DB_USER` (`batch`) и `DB_PASSWORD` (по умолчанию пустой). Для HikariCP задаются размер пула `DB_POOL_SIZE` (`10`), минимум свободных соединений `DB_MIN_IDLE` (`1`) и время ожидания соединения `DB_CONNECTION_TIMEOUT_MS` (`3000` мс).

### Запуск через rootless Podman

Проверено на Linux с Podman 5.4.2 и `pasta` (пакет `passt`). Выполняйте команды из корня проекта без `sudo`. Сокет Podman нужен для Testcontainers, но не для этого запуска.

В первом терминале (Bash) соберите и запустите `merkle-service` на хосте с GPU. Нужны Intel oneAPI DPC++, CMake 3.23+, Boost 1.81+ и Python 3.

```bash
source /opt/intel/oneapi/setvars.sh
cmake -S merkle-service -B merkle-service/build -DCMAKE_CXX_COMPILER=icpx -DCMAKE_BUILD_TYPE=Release
cmake --build merkle-service/build --target merkle-service
./merkle-service/build/merkle-service
```

Во втором терминале соберите JAR на Java 25 и образ. Если уже выполнили `mvn -f batch-api/pom.xml verify`, начните с `podman build`: [Containerfile](batch-api/Containerfile) использует готовый JAR.

```bash
mvn -f batch-api/pom.xml clean package -DskipTests
podman build -t localhost/batch-api:local batch-api

podman secret exists batch-db || \
  python3 -c 'import json, secrets; print(json.dumps({"stringData": {"password": secrets.token_hex(32)}}))' | \
  podman secret create batch-db -

podman kube play --network=pasta:-T,8081 podman.yaml
```

[Манифест](podman.yaml) запускает оба контейнера в одном поде. API доступен на `http://127.0.0.1:8080`, порт PostgreSQL на хост не публикуется. При первой инициализации БД Flyway повторяет попытки подключения. Запуск можно проверить по `podman logs batch-api`.

Параметр `-T,8081` направляет соединения из пода на `127.0.0.1:8081` хоста. Поэтому `merkle-service` не нужно открывать для локальной сети. Если меняете `MERKLE_PORT`, укажите тот же порт в `-T` и в `MERKLE_BASE_URL` в манифесте.

Остановка и повторный запуск с сохранением пакетов:

```bash
podman kube down podman.yaml
podman kube play --network=pasta:-T,8081 podman.yaml
```

Не добавляйте `--force` к `kube down`: он удалит том `batch-pgdata` с данными PostgreSQL. Сохраните и секрет `batch-db`: изменение секрета не меняет пароль в уже созданной БД.

### Тесты `batch-api`

`mvn -f batch-api/pom.xml test` запускает модульные тесты без контейнеров. `verify` дополнительно запускает интеграционные тесты на отдельном PostgreSQL 18 через Testcontainers. Рабочая БД и GPU не нужны. Для rootless Podman на Linux:

```bash
systemctl --user start podman.socket
DOCKER_HOST="unix://${XDG_RUNTIME_DIR}/podman/podman.sock" TESTCONTAINERS_RYUK_DISABLED=true \
  mvn -f batch-api/pom.xml verify
```

### Сквозной тест с GPU

`BatchGpuE2E` запускается отдельно от обычного `verify`. Нужны Java 25, Maven, Podman, CMake 3.23+, Python 3, Boost 1.81+, Intel oneAPI DPC++ и доступная для SYCL видеокарта. Из корня проекта в Bash:

```bash
source /opt/intel/oneapi/setvars.sh
cmake -S merkle-service -B merkle-service/build -DCMAKE_CXX_COMPILER=icpx -DCMAKE_BUILD_TYPE=Release
cmake --build merkle-service/build --target merkle-service
systemctl --user start podman.socket
DOCKER_HOST="unix://${XDG_RUNTIME_DIR}/podman/podman.sock" TESTCONTAINERS_RYUK_DISABLED=true \
  mvn -f batch-api/pom.xml -Dit.test=BatchGpuE2E verify
```

Тест сам запускает и останавливает `batch-api`, `merkle-service` и тестовый PostgreSQL. Оба сервиса используют свободные порты на `127.0.0.1`. Для другой директории сборки передайте Maven `-Dmerkle.executable=/полный/путь/к/merkle-service`.

Для пакетов от 1 до 4 097 переводов тест сравнивает корень с расчётом на Java через `MessageDigest`, читает пакет по HTTP, сверяет исходный и изменённый CSV и повторно читает пакет. Отсутствие GPU или исполняемого файла считается ошибкой, а не пропуском теста.

## Стек

- `batch-api` — Java 25, Spring Boot MVC, Maven.
- `merkle-service` — C++20, SYCL, Boost.Beast (Boost 1.81+), CMake. Для HTTP-теста нужен Python 3.
- Хранение данных — PostgreSQL, JDBC, HikariCP, Flyway.

## Дополнительные решения

- **Podman** — `batch-api` и PostgreSQL работают без прав root в [одном поде](podman.yaml), а `merkle-service` — на хосте с GPU.
- **JUnit и Testcontainers** — через сокет Podman запускать отдельный PostgreSQL для тестов сверки и отката транзакции при ошибке записи одной из строк. Проверять API через MockMvc, а результат вычислений на GPU отдельно сверять с расчётом на Java через `MessageDigest`.
- **GitHub Actions** — [workflow `batch-api`](.github/workflows/batch-api.yml) запускает `clean verify` на Ubuntu с JDK 25 для pull request и тегов вида `v1.2.3`. Тесты используют HTTP-заглушку и настоящий PostgreSQL через rootless Podman, GPU не нужен. Если интеграционные тесты не запустились или были пропущены, проверка не проходит. Только для релизного тега после успешной проверки Podman собирает OCI-образ из проверенного JAR и публикует его в GitHub Container Registry, например `ghcr.io/crystarm/batch-api:v1.2.3`. Для публикации используется `GITHUB_TOKEN` с правом `packages: write` только в задаче `publish`.
- **Micrometer и Prometheus** — `GET /actuator/prometheus` отдаёт метрики `batch-api`. Таймер `batch_merkle_http_seconds` измеряет HTTP-запрос к `merkle-service` и проверку ответа, без кодирования переводов и отказов открытого Circuit Breaker. `batch_db_write_seconds` измеряет транзакцию записи до `commit` или `rollback`, без ожидания соединения. Для обоих таймеров `_count` — число операций, `_sum` — суммарное время в секундах. Идентификаторы пакетов в метки не попадают.
- **Circuit Breaker** — загрузка и сверка используют общий счётчик сбоев `merkle-service` в каждом экземпляре `batch-api`. После трёх ошибок подряд (`MERKLE_FAILURE_THRESHOLD`) API на 10 секунд (`MERKLE_OPEN_DURATION`) возвращает `503` без вызова `merkle-service`. Учитываются сетевые ошибки, тайм-ауты, `5xx` и некорректные ответы. После паузы проходит только один пробный запрос. Успех сбрасывает счётчик, сбой запускает паузу заново. `GET` продолжает читать пакеты из БД.
