# iot-platform

🛠 **Инфраструктура проекта** на базе Docker Compose.

---

# Быстрый старт (deploy)

- Разворачивает всю систему локально в docker контейнерах
- Создаёт пользователя в nexus, а в keycloak — пользователей `admin` (роль `deviceapp.admin`) и `user`
  (`deviceapp.user`) и секреты клиентов
- Публикует в nexus общие модули: iot-avro, iot-common, device-api, event-api, router-manager-proto-client

сборка локальная (нужны JDK 24 и Go 1.25): `make boot` поднимает nexus, публикует в него модули, генерирует Go-код
из proto и собирает jar сервисов; `make up-local` запускает compose с `docker-compose.override.yml` (образы из
собранных jar) и настраивает keycloak:
```bash
   cd ./infrastructure
   cp .env.example .env
   cd ..
   make boot && make up-local
```

сборка в контейнерах (дольше, но надежнее): модули публикуются из контейнеров `docker-compose.build.yml`, сервисы
собираются в Docker:
```bash
   cd ./infrastructure
   cp .env.example .env
   cd ..
   make up
```

Общие модули публикуются в nexus как релизы версии `SHARED_VERSION` из Makefile; уже опубликованная версия
пропускается, перезаписать её nexus не даёт — после изменения общего модуля поднять `SHARED_VERSION` и версии
в `gradle.properties` потребителей. Сквозная проверка стенда — `infrastructure/e2e.sh`.

postman коллекция тут: [postman](infrastructure/postman)

---

## 📁 Структура

- puml диаграммы в аннотации C4 можно найти в папке [diagrams](diagrams)
- инфраструктурные сервисы описаны в `docker-compose.yml`, см. папку [infrastructure](infrastructure)
- [kafka-producer](kafka-producer) технический сервис для тестирования: выдаёт JWT пользователя (для orchestrator,
  device-service, event-service), генерирует события в топик events и сообщения в DLT
- [event-collector](event-collector) подписывается на топик events, сохраняет события в Cassandra, новые устройства и
  TECH-события публикует в топик device
- [device-collector](device-collector) подписывается на топик device, сохраняет устройства в Postgres, шардированный
  по deviceId; TECH-событие закрывает сагу (status=READY)
- [device-service](device-service) CRUD устройств и шаги саги в Postgres, шардированном по deviceId; кэш в Redis;
  защищён Keycloak
- [event-service](event-service) чтение событий из Cassandra, собранных event-collector; защищён Keycloak
- [failed-events-processor](failed-events-processor) читает events.DLT и device.DLT и архивирует сообщения в MinIO
- [orchestrator](orchestrator) единая точка входа: устройства, события, команды, сага обновления версии и её откат
  по протуханию команды
- [router-manager-service](router-manager-service) очередь команд роутерам (gRPC): хранит команды и их статусы,
  протухшие команды публикует в топик command-expired
- [router](router) имитация устройства: опрашивает и подтверждает команды router-manager-service, публикует события
  в Kafka
- общие модули: [iot-avro](iot-avro) (Avro-схемы и расчёт суток партиции событий), [iot-common](iot-common)
  (Kafka-продюсеры, DLT, batch-трейсинг), [device-api](device-api) и [event-api](event-api) (OpenAPI-клиенты)

Общая схема: ![iot-system.png](diagrams/common/iot-system.png)

Архитектура в нотации C4 (исходники `.puml` рядом с картинками, рендер — PlantUML со встроенной библиотекой C4):

- C1, системный контекст: [Context.png](diagrams/Context.png)
- C2, контейнеры: [Containers.png](diagrams/Containers.png)
- C3, компоненты и последовательности — в разделе каждого сервиса ниже и в [diagrams](diagrams)

## Гарантии и известные ограничения

- **Сага обновления версии** (orchestrator): шаг A — device-service атомарно (compare-and-set по `etag` и статусу)
  переводит устройство в `UPDATING`; шаг B — команда `UPDATE_VERSION` в router-manager-service. Если шаг B упал,
  выполняется откат; если упал и откат — ответ `502` с `compensated=false`, устройство остаётся `UPDATING`
  до ручного `rollback`. Если шаг B прошёл, но роутер так и не выполнил команду, откат делается по протуханию
  команды (ниже).
- **Завершение саги асинхронное**: роутер забирает команду, шлёт TECH-событие (`device.update=true`), event-collector
  пересылает его в топик `device`, device-collector ставит `status=READY`. Обычные события статус не меняют.
- **Идемпотентность** `POST /api/v1/devices/{id}/version`: ключ действует в пределах устройства; параллельный запрос с
  тем же ключом получает `409`, повторный после завершения — сохранённый ответ (TTL 5 минут). При недоступном Redis
  запрос выполняется без идемпотентности, от двойного запуска защищает etag.
- **Просрочка команд и откат**: `SENT` без подтверждения дольше `APP_ROUTER_MANAGER_SENT_EXPIRED` и `PENDING` дольше
  `APP_ROUTER_MANAGER_PENDING_EXPIRED` router-manager-service публикует в топик `command-expired` (Avro
  `CommandExpired`) и только после успешной публикации переводит в `ERROR` (at-least-once; несколько реплик не
  публикуют одно и то же — `FOR UPDATE SKIP LOCKED`). orchestrator по событию `UPDATE_VERSION` откатывает
  устройство на `prevVersion` из payload команды (`targetVersion`, `prevVersion`, `rollbackEtag`) под сервисным
  аккаунтом (client_credentials). `409` от device-service — устройство уже вышло из `UPDATING` (роутер успел
  отчитаться или откат уже был), повтор не нужен; сбой транспорта — ретраи до 2 минут, затем ошибка в лог и метрика
  `orchestrator_expired_command_compensation_failed`. Если роутер отчитался об обновлении уже после отката, устройство
  останется `READY` на прежней версии.
- **Хранение событий**: таблица `device_events_by_day`, партиция — устройство и сутки (UTC), поэтому партиция не
  растёт бесконечно. Запрос событий ограничен `EVENT_SERVICE_MAX_RANGE_DAYS` (31) сутками: без `from_timestamp` —
  последние 31 сутки, длиннее — `400`; страница собирается по суткам от новых к старым, `page_token` хранит сутки и
  позицию внутри них. Срок хранения не ограничен (без TTL).
- **event-service** проверяет JWT, как device-service: события читаются с ролью `deviceapp.user` или
  `deviceapp.admin`, orchestrator пробрасывает токен пользователя; `/actuator/health` и метрики открыты.
- **Consumer group**: у каждого сервиса своя группа — `spring.application.name`.
- **Трейсинг**: W3C `traceparent` сквозной: роутер (цикл опроса, команда) → gRPC → router-manager-service; роутер →
  Kafka `events` → event-collector → Kafka `device` → device-collector; orchestrator → Feign/gRPC (клиентские span
  через Micrometer Observation); router-manager-service → Kafka `command-expired` → orchestrator. Batch-слушатели
  создают span `<topic> process` со ссылками (span links) на трейсы сообщений пачки; если вся пачка из одного трейса —
  он родитель. По умолчанию семплируется 100% (`*_MANAGEMENT_TRACING_SAMPLING_PROBABILITY`, для Go —
  `OTEL_TRACES_SAMPLER`/`OTEL_TRACES_SAMPLER_ARG`) — для нагрузочных прогонов снизьте.
- **DLT**: необработанные сообщения уходят в `events.DLT` / `device.DLT` и архивируются в MinIO
  (`{дата}_{device|event}_{источник}_{topic}-{partition}-{offset}.json`, trace id — в метаданных объекта).

---

## 📄 Настройка

Перед запуском необходимо:

1. Перейти в папку `infrastructure`
2. Создать файл `.env` на основе шаблона:

   ```bash
   cd ./infrastructure
   cp .env.example .env
   ```

3.	Указать все необходимые credentials и переменные окружения в .env

## 📦 Сервисы

Будет выполнен запуск следующих сервисов:

| Сервис                    | Описание                                           | Порт(ы) хоста  |
|---------------------------|----------------------------------------------------|----------------|
| `orchestrator`            | SpringBoot service для оркестрации (бизнес логика) | `8879`         |
| `kafka-producer`          | SpringBoot service для тестирования                | `8887`         |
| `router`                  | GO service имитация устройства                     | -              |
| `router-manager-service`  | GO service для работы с устройствами (gRPC, метрики) | `8890`, `8891` |
| `failed-events-processor` | SpringBoot service для обработки сообщений в DLT   | `8880`         |
| `event-collector`         | SpringBoot service сбор событий в cassandra        | `8888`         |
| `event-service`           | SpringBoot service чтение событий из cassandra     | `8881`         |
| `device-collector`        | SpringBoot service сбор device в postgress         | `8889`         |
| `device-service`          | SpringBoot service CRUD device в postgress         | `8886`         |
| `kafka`                   | Брокер Kafka (cp-kafka 7.6, KRaft); с хоста — 9094 | `9094`         |
| `schema-registry`         | Схемы Avro для Kafka                               | `8081`         |
| `minio`                   | S3-хранилище совместимое с AWS                     | `9000`, `9001` |
| `postgres1`               | База данных PostgreSQL master 1                    | `5431`         |
| `postgres2`               | База данных PostgreSQL master 2                    | `5432`         |
| `postgres1r`              | База данных PostgreSQL replica 1                   | `5433`         |
| `postgres2r`              | База данных PostgreSQL replica 2                   | `5434`         |
| `postgres_router_manager` | База данных PostgreSQL router-manager-service      | `5439`         |
| `redis`                   | In-memory кэш с паролем (device-service)           | `6379`         |
| `redis-rms`               | In-memory кэш с паролем (router-manager-service)   | `6377`         |
| `redis-orchestrator`      | In-memory кэш с паролем (orchestrator)             | `6378`         |
| `redis-insight`           | UI для redis (device-service)                      | `5540`         |
| `cassandra`               | NoSQL база данных                                  | `9042`         |
| `grafana`                 | Визуализация метрик                                | `3000` (`GRAFANA_PORT`) |
| `prometheus`              | Мониторинг и сбор метрик                           | `9090`         |
| `kafka-exporter`          | Экспорт метрик Kafka для Prometheus                | -              |
| `cassandra-exporter`      | Экспорт метрик cassandra для Prometheus            | -              |
| `postgres-exporter`       | Экспорт метрик postgres для Prometheus             | `9187`         |
| `kafka-ui`                | Kafka-UI для удобства просмотра                    | `8099`         |
| `keycloak`                | IAM, JWT для orchestrator, device-service и event-service | `7878`  |
| `nexus`                   | nexus для выгрузки библиотек                       | `7777`         |
| `loki`                    | Хранилище логов                                    | -              |
| `tempo`                   | Хранилище трейсов                                  | `3200`         |
| `alloy`                   | Сбор логов и трейсов (OTLP), UI — 9080             | `4317`, `4318`, `9080` |
| `cadvisor`                | Метрики контейнеров                                | `8180`         |
| `node-exporter`           | Метрики хоста                                      | `9111`         |

⚠️ **Важно:**  Убедитесь, что у Docker достаточно памяти и CPU. В Docker Desktop (Windows/Mac) можно выделить, например, 4+ ГБ RAM. Иначе рискуете столкнуться с тормозами или перезапусками контейнеров (особенно Java-сервисы как Keycloak могут потреблять >512МБ).

### grafana:
Доступны Dashboards с метриками 
 > [GRAFANA](http://localhost:3000) \
 > [PROMETHEUS](http://localhost:9090)

#### Скриншоты dashboard:

<details>
<summary>cassandra</summary>

![cassandra.png](pics/cassandra.png)

</details>

<details>
<summary>kafka</summary>

![kafka.png](pics/kafka.png)

</details>

<details>
<summary>postgres</summary>

![postgres.png](pics/postgres.png)

</details>

<details>
<summary>spring</summary>

![spring.png](pics/spring.png)

</details>

<details>
<summary>minio</summary>

![minio.png](pics/minio.png)

</details>

<details>
<summary>device-events-metrics</summary>

![device-events-metrics.png](pics/device-events-metrics.png)

</details>

<details>
<summary>device-service-metrics</summary>

![device-service-metrics.png](pics/device-service-metrics.png)

</details>

<details>
<summary>router-manager-service</summary>

![failed-events-processor.png](pics/router-manager-service-common.png)

![failed-events-processor-custom.png](pics/router-manager-service-custom.png)


</details>

## 🚀 Запуск

Из корня проекта доступны команды через `Makefile`.

Справка:

   ```bash
   make help
   ```

# Описание сервисов

## orchestrator

### Процесс

- взаимодействует с device-service и event-service (REST/Feign, JWT пользователя), router-manager-service (gRPC)
- реализует сагу обновления версии устройства с компенсацией и идемпотентностью (Redis)
- по событию command-expired из Kafka откатывает устройство под сервисным аккаунтом (client_credentials)
- api закрыт с помощью keycloak

API: [orchestrator-api.yml](orchestrator/src/main/resources/openapi/orchestrator-api.yml)

<details>

<summary>Компоненты сервиса</summary>

![orchestrator-component.png](diagrams/orchestrator/orchestrator-component.png)

</details>

<details>

<summary>Логическая последовательность</summary>

![orchestrator-sequence-saga.png](diagrams/orchestrator/orchestrator-sequence-saga.png)

![orchestrator-sequence-events.png](diagrams/orchestrator/orchestrator-sequence-events.png)

</details>

### Технологии:
- Язык программирования: Java 24
- Фреймворк: Spring Boot 3.5
- Обмен сообщениями: REST, gRPC, Apache Kafka (Avro)
- keycloak
- Тестирование и окружение: Testcontainers (Redis, Postgres, Keycloak), WireMock
- Система сборки: Gradle

## event-collector

### Процесс

- подписывается на Kafka-топик events,
- получает события в формате Avro (валидация через Schema Registry),
- сохраняет события в Apache Cassandra для аналитики,
- публикует в Kafka-топик device новые устройства и все TECH-события (сигнал завершения саги от роутера);
  устройство помечается известным только после успешной отправки.

<details>

<summary>Компоненты сервиса</summary>

![event-collector-component.png](diagrams/event-collector/event-collector-component.png)

</details>

<details>

<summary>Логическая последовательность</summary>

![event-collector-sequence.png](diagrams/event-collector/event-collector-sequence.png)

</details>

### Технологии:
- Язык программирования: Java 24
- Фреймворк: Spring Boot 3.5
- Обмен сообщениями: Apache Kafka
- Сериализация: Avro (Confluent Schema Registry)
- Хранилище: Apache Cassandra
- Тестирование и окружение: Testcontainers (Kafka, Cassandra, Schema Registry)
- Система сборки: Gradle

## event-service

### Процесс

- Проверяет JWT (Keycloak, роль `deviceapp.user` / `deviceapp.admin`);
- Подключается к cassandra;
- Получает события по заданным в запросе критериям

API: [event-api.yml](event-service/src/main/resources/openapi/event-api.yml)

<details>

<summary>Компоненты сервиса</summary>

![event-service-component.png](diagrams/event-service/event-service-component.png)

</details>

<details>

<summary>Логическая последовательность</summary>

![event-service-sequence.png](diagrams/event-service/event-service-sequence.png)

</details>

### Технологии:
- Язык программирования: Java 24
- Фреймворк: Spring Boot 3.5
- Обмен сообщениями: REST
- Хранилище: Apache Cassandra
- keycloak (resource server)
- Тестирование и окружение: Testcontainers (Cassandra)
- Система сборки: Gradle

## device-collector

- получает из Kafka-топика device новые устройства и TECH-сигналы завершения обновления в формате Avro (валидация
  через Schema Registry)
- сохраняет/обновляет устройства в PostgreSQL (`t_device`) пачкой `INSERT ... ON CONFLICT`, используя шардирование
  через Apache ShardingSphere; TECH-сигнал переводит устройство в `READY` (закрывает сагу)
- при старте применяет Flyway-миграции на каждом primary-шарде
- при сбое БД повторяет запись, затем отправляет устройства в device.DLT; экспортирует метрики.

<details>

<summary>Компоненты сервиса</summary>

![device-collector-component.png](diagrams/device-collector/device-collector-component.png)

</details>

<details>

<summary>Логическая последовательность</summary>

![device-collector-sequence.png](diagrams/device-collector/device-collector-sequence.png)

</details>

### Технологии:
- Язык программирования: Java 24
- Фреймворк: Spring Boot 3.5
- Обмен сообщениями: Apache Kafka
- Сериализация: Avro (Confluent Schema Registry)
- Шардирование: ShardingSphere
- Хранилище: Postgres
- Тестирование и окружение: Testcontainers (Kafka, Postgres, Schema Registry)
- Система сборки: Gradle

## device-service

- CRUD операции над устройствами в PostgreSQL, используя шардирование через Apache ShardingSphere (2 шарда по
  `device_id`, у каждого реплика для чтения)
- шаги саги: `PATCH /api/v1/devices/{id}/version` (версия + `UPDATING`) и `POST .../version/rollback` (откат,
  `READY`) — compare-and-set по `etag` и статусу, конфликт — `409`
- между приложением и базой есть redis (кэш устройств, TTL 5 минут; устройство в `UPDATING` читается из БД;
  для CRUD отключается `DEVICE_SERVICE_REDIS_ENABLED=false`)
- экспортирует метрики
- api защищен keycloak

<details>

<summary>Компоненты сервиса</summary>

![device-service-component.png](diagrams/device-service/device-service-component.png)

</details>

<details>

<summary>Логическая последовательность</summary>

![device-service-sequence.png](diagrams/device-service/device-service-sequence.png)

</details>

### Технологии:
- Язык программирования: Java 24
- Фреймворк: Spring Boot 3.5
- Обмен сообщениями: REST
- Шардирование: ShardingSphere
- Хранилище: Postgres
- keycloak
- Тестирование и окружение: Testcontainers (Postgres, Redis, Keycloak)
- Система сборки: Gradle

<details>

<summary>
дополнительная информация
</summary>

### API Documentation

OpenAPI спецификация: [device-api.yml](device-api/src/main/resources/openapi/device-api.yml)

Для отправки запросов на end-point согласно спецификации, необходимо создать JWT токен, для
этого есть отдельный endPoint в [kafka-producer](kafka-producer)
> http://localhost:8887/auth/token?login=admin&password=admin \
> эти и другие запросы есть в [postman](infrastructure/postman)

</details>

## failed-events-processor

- Подписывается на Kafka Dead Letter Topics `events.DLT` и `device.DLT` и получает сообщения (`DeviceEventError`,
  `DeviceError`), которые не удалось обработать другим сервисам.
- Формирует на основе этих сообщений структурированные JSON-файлы.
- Сохраняет полученные JSON-файлы в объектное хранилище MinIO (bucket `MINIO_BUCKET_NAME` создаётся при старте; при
  ошибке MinIO — повтор с backoff).
- Экспортирует метрики и healthcheck для мониторинга.

<details>

<summary>Компоненты сервиса</summary>

![failed-events-processor-component.png](diagrams/failed-events-processor/failed-events-processor-component.png)

</details>

<details>

<summary>Логическая последовательность</summary>

![failed-events-processor-sequence.png](diagrams/failed-events-processor/failed-events-processor-sequence.png)

</details>

### Технологии:

- Язык программирования: Java 24
- Фреймворк: Spring Boot 3.5
- Обмен сообщениями: Kafka
- Сериализация: Avro (Confluent Schema Registry)
- Хранилище: Minio
- Тестирование и окружение: Testcontainers (Kafka, Minio, Schema Registry)
- Система сборки: Gradle

## router-manager-service

gRPC API на Go:

- Позволяет отправлять команды одному или всем роутерам.
- Сохраняет команды и статус их обработки в PostgreSQL, кэш serial → router id в Redis.
- Отдаёт роутерам команды по их серийному номеру (`router_serial`) по запросу.
- Принимает подтверждение выполнения команд от роутеров.
- Команды без подтверждения дольше `APP_ROUTER_MANAGER_SENT_EXPIRED` / `APP_ROUTER_MANAGER_PENDING_EXPIRED` публикует
  в топик command-expired и переводит в ERROR.

<details>

<summary>Компоненты сервиса</summary>

![router-manager-service-component.png](diagrams/router-manager-service/router-manager-service-component.png)[router-manager-service-component.puml](diagrams/router-manager-service/router-manager-service-component.puml)

</details>

<details>

<summary>Логическая последовательность</summary>

![router-manager-service-sequence.png](diagrams/router-manager-service/router-manager-service-sequence.png)

</details>

### Технологии:

- Язык программирования: Go 1.25
- gRPC API, пакет `ts.andrey.routermanager`
- Хранилище: PostgreSQL (подключение через pgx), Redis
- Kafka (kafka-go, Avro + Schema Registry), OpenTelemetry
- Тестирование и окружение: Testcontainers (PostgreSQL); Redis тесты берут из конфигурации (`make gotest`)

proto можно найти тут [roma.proto](router-manager-service/protobuf/roma.proto)

jmeter .JMX брать тут: [router-manager-service.jmx](infrastructure/jmeter/router-manager-service.jmx)

## router

Имитация устройства

- С заданным интервалом запрашивает команды у router-manager-service
- При получении команды публикует TECH-событие в Kafka и только после успешной отправки подтверждает команду
- С заданным интервалом публикует события STATUS в kafka
- Серийный номер — `ROUTER_SERIAL` (без него — случайный ULID при старте)

### Технологии:

- Язык программирования: Go 1.25
- gRPC подключение к router-manager-service
- kafka producer для публикации событий в топик events
- OpenTelemetry: span цикла опроса и команды, traceparent в gRPC и Kafka

## kafka-producer

Технический сервис для ручных проверок и нагрузки:

- `GET /auth/token?login=&password=` — JWT пользователя из Keycloak (password grant, клиент `device-service`)
- `GET /api/kafka/send/generate?messageCount=&deviceCount=&saveDevice=` — генерирует события в топик events;
  `saveDevice=true` переиспользует один пул deviceId между запросами
- `POST /api/kafka/send` — отправляет в events переданные события (Avro `DeviceEvent`)
- `POST /api/kafka/dlt/events/send`, `POST /api/kafka/dlt/device/send` — пишут сообщения в events.DLT / device.DLT
  (проверка failed-events-processor)

### Технологии:

- Язык программирования: Java 24
- Фреймворк: Spring Boot 3.5
- Обмен сообщениями: REST, Apache Kafka (Avro, Confluent Schema Registry)
- Тестирование: JUnit (генератор сообщений)
- Система сборки: Gradle
