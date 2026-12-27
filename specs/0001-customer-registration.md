# 0001 — Customer registration

**Status:** In review\
**Author:** Codex · **Date:** 2026-12-27 · **Reviewers:** Unassigned\
**Related:** [README](../README.md), [customer schema](../src/main/resources/db/migration/V1__create_order_schema.sql), [local realm](../keycloak/order-platform-realm.json)

## Problem

Order creation requires an existing customer public ID. A client onboarding a customer today cannot register them through HTTP and must rely on a preloaded record or database access.

## Goals

- **AC-01** Given a valid authorized `POST /customers`, commit one customer with the submitted document and name, a server-generated public UUIDv7, equal server creation and update instants, and `0.0000` in the requested currency. Return `201 Created` with exactly `id`, `name` and `currency`. Never expose the internal key or document in response data or errors.
- **AC-02** Given an authorized request with a missing, null or blank field, document over 50 characters, name over 200 characters, malformed or unknown currency, malformed JSON or an unknown property including server-owned fields, return `400` without writing a customer. Accept valid values at both length limits.
- **AC-03** Given an existing document, return `409` and preserve the complete original row. For concurrent valid requests sharing a new document, exactly one returns `201`, all others return `409` and only the winner's row persists.
- **AC-04** Given absent or invalid authentication, return `401`. Given a valid token lacking `customers:write`, return `403`. Neither case writes data. Preserve existing order permissions.
- **AC-05** Given the returned public ID as an item's `customerId` in a valid `POST /orders` with `orders:write`, return `201` and persist the order linked to that customer. Registration alone creates no order or payment work.
- **AC-06** Given a freshly imported local realm, following the README yields a token with the required audience and scopes, successful registration and an order using its ID. The read-only client cannot register customers.

## Non-goals

Customer lookup, updates, deletion, balance funding, document verification, payment success and changes to order processing are outside scope.

## Constraints

Keep the domain JDK-only. Reuse the existing customer model, UUIDv7 generation, injected `Clock`, PostgreSQL constraints and stateless JWT validation. Add no dependencies or schema changes.

## Proposed design

### Architecture

```mermaid
flowchart LR
    subgraph External clients
        Client
    end
    subgraph Identity provider
        Keycloak
    end
    subgraph Order Platform
        Security --> Controller --> RegistrationService --> CustomerPersistenceAdapter
        Security --> OrderController --> OrderService --> CustomerPersistenceAdapter
    end
    subgraph Database
        Customers[(customers)]
    end
    Client -->|client credentials| Keycloak
    Keycloak -->|access token| Client
    Client -->|bearer token and JSON| Security
    CustomerPersistenceAdapter -->|insert or check public IDs| Customers
```

Add a POST matcher requiring `SCOPE_customers:write` before the deny-all rule. Keep issuer, audience and expiry checks. Map validated web input to a domain service that calls `Customer.create` with the generated ID and one clock reading. A narrow customer insertion port implemented by `CustomerPersistenceAdapter` isolates the write from the existing existence lookup. Map the result explicitly to a response DTO.

### Data model

Reuse `customers` and `CustomerEntity.from`. PostgreSQL assigns the private sequence key. `uq_customers_public_id` protects the public ID and `uq_customers_document` arbitrates duplicates. `Money.zero` initializes the scale-four balance. Assume exact document equality with case and whitespace preserved, following `Customer.create` and the existing unique constraint. No migration or backfill is needed.

### API and interfaces

`POST /customers` accepts `application/json` with three required strings. Use existing Java string length and blank checks. Require three uppercase ASCII letters recognized by `Currency.getInstance`, consistent with order input.

```json
{"document":"DOC-123","name":"Alex Lee","currency":"CAD"}
```

`201 Created`

```json
{"id":"01912345-6789-7abc-8123-456789abcdef","name":"Alex Lee","currency":"CAD"}
```

Example `409` problem detail

```json
{"title":"Conflict","status":409,"detail":"Customer document already registered"}
```

Use existing problem responses for invalid requests and preserve security filter responses. Add `customers:write` as a token scope for the local `order-platform-read-write` client only. Document realm refresh, client credentials token acquisition, bearer header, example request and response, errors and passing `id` into an order item. Existing token permissions for orders remain sufficient for orders.

### Failure modes

Insert and flush within one transaction. Translate only a violation of `uq_customers_document` into a domain conflict and roll back. Propagate unrelated database failures as sanitized 5xx errors. Return success only after commit. A timeout or lost response can leave the caller uncertain about commit. Retrying the same document after commit returns `409` without disclosing the existing ID. Keep existing timeouts and avoid automatic retries.

## Threat model

### Assets, actors and trust boundaries

External clients submit personal data and bearer tokens. Keycloak issues credentials trusted by the API after validation. The service crosses the database boundary to store customer identity, timestamps and balances. Protect customer confidentiality, uniqueness and order associations.

### STRIDE analysis

| Category | Scenario | Likelihood | Impact | Mitigation |
| --- | --- | --- | --- | --- |
| Spoofing | Forged or expired token | Medium | High | Validate signature, issuer, audience and lifetime |
| Tampering | Client supplies balance, ID or timestamps | Medium | High | Reject unknown properties and construct server-owned values in the domain |
| Repudiation | Client disputes registration | Low | Medium | Correlate request outcome and authenticated client identifier without payloads |
| Information disclosure | Document appears in conflict details or SQL diagnostics | Medium | High | Allowlist response fields, sanitize errors and suppress sensitive database details in logs |
| Denial of service | Repeated inserts contend on one document | Medium | Medium | Authenticate first, bound fields and keep insert transactions short |
| Elevation of privilege | Order-only token registers customers | Medium | High | Enforce the dedicated POST authority and test scope separation |

### Residual risks

Authorized writers can infer document existence from `409`. Field limits do not prevent sustained traffic. Reassess client grants and rate limits before wider exposure.

### Secrets and personal data

Use existing Keycloak client secret storage and rotation procedures where available. Rotate credentials in Keycloak and update client configuration together. Use placeholders in examples. Keep tokens, names and documents out of diagnostics. Store names and documents in `customers` under existing database access, backup and retention practices. This change introduces no deletion workflow or additional personal data store.

## Alternatives considered

A pre-insert document lookup can detect ordinary duplicates early but adds a round trip and still races with concurrent inserts. Relying on the existing unique constraint handles both paths in one write.

## Rollout

Configure the scope and intended client grant, refresh existing local realms, obtain a new token and deploy the endpoint with the README. Smoke-test registration and order creation. Stop rollout on unauthorized writes, sensitive response data, duplicate rows or broken order creation. Roll back the application and remove the new grant. Retain committed customers and order references.

## Open questions

No blocking decisions identified. Proposed defaults are exact document matching and the existing order currency policy. Any future document normalization needs a separate review of existing records and collisions.

## Test plan

Release checks

- **AC-01, AC-02** Use deterministic domain service tests with fixed time and ID generation. Exercise valid input, boundary lengths, invalid fields, unknown properties and malformed JSON through `CustomerApiIntegrationTest` with real PostgreSQL and Flyway. Assert exact response keys and persisted values, including UUID version and equal timestamps. Check rejected requests leave state unchanged.
- **AC-03** Submit sequential duplicates with different names and currencies against a funded customer and compare every column before and after. Synchronize independent concurrent HTTP requests on a fresh document and verify statuses, count and winner data. Verify unrelated persistence failures do not map to `409`.
- **AC-04** Cover missing and invalid tokens, order-only scopes and valid customer scope through the security chain. Verify zero writes on denial and that customer-only access cannot create orders.
- **AC-05** Register through HTTP, verify no order or outbox write, then submit the returned ID through the existing order API and check the persisted association.
- **AC-06** Exercise the README against a fresh local Keycloak import with both clients. Verify audience, scope grants and actual endpoint outcomes. Run `./gradlew unitTest` and `./gradlew check` with Docker and the required LocalStack token for full verification.

## Success metrics

Proposed post-launch targets for the first seven days. Use controlled synthetic requests in the deployed sandbox, sanitized HTTP outcomes and restricted database checks. Report absent observations as unmeasured.

| Goal | Source and target |
| --- | --- |
| AC-01 | Every daily valid probe returns the exact response and creates one correct row |
| AC-02 | Every daily invalid probe returns `400` with no write |
| AC-03 | Each daily duplicate pair yields one success and one conflict with one unchanged winning row |
| AC-04 | All daily unauthenticated and under-scoped probes return `401` and `403` respectively with no writes |
| AC-05 | Every daily registration-to-order probe creates the correct association |
| AC-06 | One fresh-realm walkthrough during the week succeeds with the documented writer and rejects the reader |
