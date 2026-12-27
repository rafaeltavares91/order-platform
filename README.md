# Order Platform

A learning sandbox for practicing backend development through an order-processing service. It uses
Java 25 and Spring Boot, persists data in PostgreSQL with Flyway migrations, secures HTTP APIs with
OAuth 2.0, and exercises SNS/SQS messaging locally through LocalStack.

## Requirements

- Java 25 (Gradle can provision a matching toolchain automatically)
- Docker with Docker Compose for the local database and integration tests

## Run locally

LocalStack releases starting with `2026.3.0` require authentication. Create a free non-commercial
LocalStack Hobby account, copy an auth token, and expose it only in your local shell or an ignored
`.env` file. Never commit the token.

Start the dependencies and wait until PostgreSQL, LocalStack, and Keycloak are ready:

```shell
export LOCALSTACK_AUTH_TOKEN=your-token
docker compose up -d --wait postgres localstack keycloak
```

Confirm that all three services are healthy before starting the application:

```shell
docker compose ps
```

Then run the application:

```shell
./gradlew bootRun --args='--spring.profiles.active=local'
```

To run the HTTP API without SNS/SQS while obtaining a LocalStack token, start only PostgreSQL and
Keycloak and disable messaging for the application process:

```shell
docker compose up -d --wait postgres keycloak
MESSAGING_ENABLED=false ./gradlew bootRun --args='--spring.profiles.active=local'
```

If startup fails with `SdkClientException` connecting to `localhost:4566`, the AWS SDK is reporting
that LocalStack is unavailable. Check `docker compose ps` and `docker compose logs localstack`; the
usual cause is a missing or invalid `LOCALSTACK_AUTH_TOKEN`.

The `local` and `dev` profiles create three sample customers on startup. Their fixed IDs are
`01994d56-1200-7000-8000-000000000004`, `01994d56-1200-7000-8000-000000000005`, and
`01994d56-1200-7000-8000-000000000006`. Existing sample customers are preserved, so restarting
the application does not duplicate them.

The LocalStack initializer creates the SNS topics, SQS queues, subscriptions, filters, queue policies, and dead-letter queues. Keycloak imports a development realm with machine-to-machine clients. All credentials in `compose.yaml` and the realm file are development-only.

Keycloak skips existing realms on import. For a disposable local realm, run
`docker compose up -d --force-recreate --wait keycloak` to reload the bundled realm.
This discards container-local Keycloak edits. For a retained realm, add the
`customers:write` default scope only to `order-platform-read-write` and enable inclusion
in the token scope. Obtain a fresh token after changes.

Use Bash, curl and jq. Enter the writer secret from the local realm file when prompted.
The token must include audience `order-platform-api` and scopes `customers:write`,
`orders:write` and `orders:read`.

```shell
read -rsp 'Writer client secret: ' WRITER_SECRET
ACCESS_TOKEN=$(curl --fail --silent --request POST \
  http://localhost:8081/realms/order-platform/protocol/openid-connect/token \
  --user "order-platform-read-write:$WRITER_SECRET" \
  --data grant_type=client_credentials | jq --raw-output .access_token)
```

## API

Register a customer with a new document. Document and name must be nonblank strings
of at most 50 and 200 characters respectively. Document matching preserves case and spaces.
Supply an uppercase ISO currency code. Registration starts the balance at zero.

```shell
CUSTOMER=$(curl --fail-with-body --silent --show-error http://localhost:8080/customers \
  --header 'Content-Type: application/json' \
  --header "Authorization: Bearer $ACCESS_TOKEN" \
  --data '{"document":"DOC-123","name":"Alex Lee","currency":"CAD"}') &&
  CUSTOMER_ID=$(jq -er .id <<< "$CUSTOMER") && echo "$CUSTOMER"
```

Example `201 Created` response

```json
{"id":"01912345-6789-7abc-8123-456789abcdef","name":"Alex Lee","currency":"CAD"}
```

Invalid input or extra fields return `400`. Missing or invalid credentials return `401`.
Repeat token acquisition with `order-platform-read-only` and its own secret to verify
that registration returns `403` without `customers:write`. Keep the writer token for orders.
An existing document returns `409` without revealing the ID. A timeout or `5xx` may
leave the outcome uncertain. Retrying after a successful commit returns `409`.

Use the returned public ID in an order item. Expect `201 Created` with `orders:write`.

```shell
curl --include http://localhost:8080/orders \
  --header 'Content-Type: application/json' \
  --header "Authorization: Bearer $ACCESS_TOKEN" \
  --data "$(jq -n --arg customer "$CUSTOMER_ID" '{
    creditDate:"2099-09-15", items:[{customerId:$customer,amount:25,currency:"CAD"}]
  }')"
```

Create an order with the local sample customers:

```shell
curl --request POST http://localhost:8080/orders \
  --header 'Content-Type: application/json' \
  --header "Authorization: Bearer $ACCESS_TOKEN" \
  --data '{
    "creditDate": "2099-09-15",
    "items": [
      {
        "customerId": "01994d56-1200-7000-8000-000000000004",
        "amount": 20.5000,
        "currency": "CAD"
      },
      {
        "customerId": "01994d56-1200-7000-8000-000000000005",
        "amount": 4.5000,
        "currency": "CAD"
      }
    ]
  }'
```

Customers referenced by `customerId` must already exist. The application calculates `totalAmount` from the items; clients cannot supply it. All items in an order must use the same currency.

Retrieve an order:

```shell
curl --header "Authorization: Bearer $ACCESS_TOKEN" http://localhost:8080/orders/{orderId}
```

New orders are persisted as `WAITING_PAYMENT`. The same transaction stores a `PaymentRequested.v1` outbox event, which is retried until it is published to the `payment-requested` SNS topic. LocalStack routes it to the `payment-requested` SQS queue through a filtered subscription.

Publish a local payment confirmation through the `payment-confirmed` SNS topic:

```shell
./localstack/publish-payment-confirmed.sh {orderId} PAY-001 25.0000 CAD
```

The `payment-confirmed` consumer validates the amount and currency and atomically credits all customers and changes the order and its items to `CREDITED`. Message and payment identifiers make retries idempotent. Invalid messages are retried and eventually moved to `payment-confirmed-dlq`.

The API is an OAuth2 Resource Server. `POST /orders` requires `orders:write`, `GET /orders/{id}` requires `orders:read`, and health endpoints remain public. Authentication uses Keycloak locally; a future Cognito user pool can issue equivalent client-credentials tokens by changing the configured issuer, JWK set, and audience.

Health endpoints are available at `/actuator/health`, `/actuator/health/liveness`, and `/actuator/health/readiness`.

## Architecture

The project follows a **Pragmatic Layered Architecture with Decoupled Domain**. It is split into two Gradle modules that together produce a single deployable Spring Boot application:

```text
root Spring Boot application
  web, persistence, messaging, configuration
                    |
                    | implementation(project(":domain"))
                    v
framework-free :domain Java library
  model, exceptions, ports, services
```

- `:domain` contains business entities and invariants in `domain.model`, use-case coordination in `domain.service`, and contracts for meaningful external capabilities in `domain.port`.
- The root module contains the HTTP API, JPA persistence, broker integration, runtime configuration, and infrastructure implementations such as UUID generation.

The dependency direction is enforced at build time. The root application declares a dependency on `:domain`, but `:domain` does not depend on the root module and has no external dependencies on its main runtime classpath. With the current build, domain code therefore cannot compile against Spring, JPA, HTTP DTOs, persistence entities, messaging representations, or configuration classes. Its JUnit, Mockito, AssertJ, and ArchUnit dependencies exist only on the test classpath.

ArchUnit provides a complementary safeguard. If a framework or infrastructure dependency is later added to the domain build, the architecture test still rejects imports that violate the boundary. A separate rule prevents the web layer from depending directly on persistence. The Gradle dependency graph and architecture tests therefore protect the same direction at different levels.

At runtime, controllers call domain services, domain services express required external operations through ports, and infrastructure adapters in the root module implement those ports. `OrderConfiguration` is the composition root: Spring owns the wiring and creates the plain Java domain services with their port implementations, `Clock`, and identifier generator. This keeps framework annotations and runtime assembly outside the domain.

HTTP DTOs, persistence entities, messaging representations, and domain models remain separate and are mapped explicitly across boundaries. Controllers may call services directly, and new ports or layers are introduced only when they solve a concrete isolation or testability problem.

Dependency and project-plugin coordinates are centralized in `gradle/libs.versions.toml`; the root application retains the Spring Boot and Spring Cloud AWS platforms, while `:domain` uses only test-specific dependencies and the JUnit platform.

This is not intended to be a strict implementation of Hexagonal Architecture, Ports and Adapters, Clean Architecture, or another named pattern. The module boundary exists to make the chosen dependency direction explicit, not to require an abstraction for every class.

Flyway exclusively owns the schema. Hibernate validates it and never creates or updates it. Production deployments should run Flyway with a dedicated migration identity before rolling out application instances; the runtime database identity should have only data-access privileges.

The current development schema is intentionally defined as a clean baseline migration. If a local volume was created with an older schema, recreate it before starting the application:

```shell
docker compose down --volumes
docker compose up -d postgres
```

## Tests

Enable the versioned Git hooks once per clone:

```shell
git config core.hooksPath .githooks
```

The pre-commit hook runs the fast unit and architecture test suite:

```shell
./gradlew unitTest
```

The pre-push hook and CI run the complete suite, including integration tests:

```shell
./gradlew check
```

The project uses a pragmatic testing strategy aligned with its layered architecture:

- Domain and service behavior is covered by focused, fast unit tests without Spring.
- Controller and API behavior should be covered by application integration tests exercising the complete HTTP-to-PostgreSQL flow without mocked services or repositories.
- Testcontainers provides real PostgreSQL instances and Flyway initializes integration-test schemas.
- Dedicated persistence integration tests are reserved for custom queries, important constraints, non-trivial mappings, locking, concurrency, or transaction behavior.
- Tests target meaningful observable behavior rather than framework internals or a numeric coverage percentage.

Database-backed tests require Docker; CI provides it so integration tests execute as part of the required check.
The LocalStack topology test also requires the `LOCALSTACK_AUTH_TOKEN` environment variable. CI reads it from a repository secret with the same name.

## Explicit initial decisions

- Base package: `dev.study.orderplatform`
- Unversioned resource-oriented URLs
- Application-generated UUIDv7 identifiers
- Money: `BigDecimal`, ISO 4217 currency, `numeric(19,4)`, and no implicit rounding
- Time: `Instant`/`timestamptz` for creation events and `LocalDate`/`date` for scheduled business dates; time-dependent behavior receives a `Clock`
- PostgreSQL 18.6 for local development and tests
- Internal `BIGINT` primary keys generated by database sequences and unique UUIDv7 public identifiers
- Orders contain one or more customer items and derive their persisted total from those items
- Separate `orders`, `order_items`, and `customers` tables with internal `BIGINT` foreign keys and without implicit JPA relationships
- Spring MVC and JPA; reactive infrastructure is intentionally absent
- SNS topics fan out events to dedicated SQS queues; delivery is at least once and consumers are idempotent
- A transactional outbox protects order creation from broker availability and an inbox deduplicates consumed events
