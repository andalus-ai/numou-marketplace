# Marketplace adapter contract tests

This module publishes reusable JUnit 5 abstract test suites as the Maven test-jar
classifier `tests`. It adds no runtime dependency to Marketplace or host services.

Host adapters should add the artifact as a test-scoped dependency:

```xml
<dependency>
  <groupId>tech.kayys.numou</groupId>
  <artifactId>numou-marketplace-contract-tests</artifactId>
  <version>${numou.version}</version>
  <type>test-jar</type>
  <classifier>tests</classifier>
  <scope>test</scope>
</dependency>
```

Extend the relevant abstract suite in the adapter's test source set and provide
the real adapter wired to an isolated test database/service:

- `CheckoutInventoryReservationContract`: identical tenant/key/payload replay
  returns the same reservation; changed payload under the same tenant/key conflicts.
- `CheckoutSellerOrderContract`: identical tenant/key/payload replay returns
  the same authoritative seller order; changed payload conflicts.

The abstract suites intentionally do not create fake adapters or claim to prove
transactionality by themselves. Run them against each concrete adapter's real
persistence implementation (for example PostgreSQL/Testcontainers), and add
adapter-specific tests for concurrent claims, rollback, tenant isolation,
reservation expiry, and recovery after process interruption.

Pricing is not assigned an idempotency key by the current checkout port. Its
contract remains request/response integrity: the Marketplace coordinator validates
the quote's tenant/buyer-scoped context, quote identity, line coverage, seller,
offering, quantity, currency, and validity before reserving stock.
