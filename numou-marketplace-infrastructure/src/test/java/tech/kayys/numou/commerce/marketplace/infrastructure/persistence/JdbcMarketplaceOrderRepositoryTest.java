package tech.kayys.numou.commerce.marketplace.infrastructure.persistence;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tech.kayys.numou.commerce.marketplace.domain.MarketplaceOrder;
import tech.kayys.numou.commerce.marketplace.domain.MarketplaceOrderLine;
import tech.kayys.numou.commerce.marketplace.domain.MarketplaceOrderStatus;
import tech.kayys.numou.commerce.marketplace.application.MarketplaceOrderRequestFingerprint;
import tech.kayys.numou.commerce.marketplace.application.MarketplaceOrderIdempotencyConflictException;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@Testcontainers(disabledWithoutDocker = true)
class JdbcMarketplaceOrderRepositoryTest {
    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");
    private JdbcMarketplaceOrderRepository repository;

    @BeforeEach
    void setUp() {
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setURL(POSTGRES.getJdbcUrl());
        ds.setUser(POSTGRES.getUsername());
        ds.setPassword(POSTGRES.getPassword());
        repository = new JdbcMarketplaceOrderRepository(ds);
        org.flywaydb.core.Flyway.configure().dataSource(ds).locations("classpath:db/migration").load().migrate();
    }

    @Test
    void persistsOrderAndLinesAtomicallyAndScopesReadsByTenant() {
        MarketplaceOrder order = order();
        repository.create(order);

        MarketplaceOrder loaded = repository.findByTenantAndId("tenant-a", order.id()).orElseThrow();
        assertEquals(order.id(), loaded.id());
        assertEquals(order.buyerId(), loaded.buyerId());
        assertEquals(order.lines(), loaded.lines());
        assertEquals(MarketplaceOrderStatus.CREATED, loaded.status());
        assertTrue(repository.findByTenantAndId("tenant-b", order.id()).isEmpty());
    }

    @Test
    void statusCompareAndSetAllowsOnlyOneConcurrentTransition() {
        MarketplaceOrder order = order();
        repository.create(order);
        MarketplaceOrder submitted = order.submit(order.updatedAt().plusSeconds(1));

        assertTrue(repository.replaceIfCurrentStatus("tenant-a", order.id(), MarketplaceOrderStatus.CREATED, submitted));
        assertFalse(repository.replaceIfCurrentStatus("tenant-a", order.id(), MarketplaceOrderStatus.CREATED, submitted));
        assertEquals(MarketplaceOrderStatus.SUBMITTED,
                repository.findByTenantAndId("tenant-a", order.id()).orElseThrow().status());
        assertFalse(repository.replaceIfCurrentStatus("tenant-b", order.id(), MarketplaceOrderStatus.SUBMITTED, submitted));
    }

    @Test
    void failedLineInsertRollsBackHeader() {
        MarketplaceOrder order = order();
        // The aggregate has already validated line values; duplicate line identifiers violate the DB uniqueness key.
        MarketplaceOrder duplicateLines = MarketplaceOrder.create(UUID.randomUUID(), "tenant-a", "buyer-a",
                List.of(line("same"), line("same")), "IDR", order.createdAt());
        assertThrows(MarketplacePersistenceException.class, () -> repository.create(duplicateLines));
        assertTrue(repository.findByTenantAndId("tenant-a", duplicateLines.id()).isEmpty());
    }


    @Test
    void idempotentCreateReturnsOriginalOrderAndRejectsChangedPayload() {
        MarketplaceOrder proposed = order();
        String fingerprint = MarketplaceOrderRequestFingerprint.calculate(
                proposed.tenantId(), proposed.buyerId(), proposed.currency(), proposed.lines());
        MarketplaceOrder first = repository.createOrGet("tenant-a", "checkout-key", fingerprint, proposed);
        MarketplaceOrder retryCandidate = order();
        MarketplaceOrder retry = repository.createOrGet("tenant-a", "checkout-key", fingerprint, retryCandidate);
        assertEquals(first.id(), retry.id());
        assertTrue(repository.findByTenantAndId("tenant-a", retryCandidate.id()).isEmpty());

        MarketplaceOrderLine changed = new MarketplaceOrderLine("line-1", "different-product", "offering-1",
                "seller-1", "Fresh produce", new BigDecimal("2.000"), "kg",
                new BigDecimal("12500.00"), "IDR");
        MarketplaceOrder changedOrder = MarketplaceOrder.create(UUID.randomUUID(), "tenant-a", "buyer-a",
                List.of(changed), "IDR", Instant.parse("2026-12-25T00:00:00Z"));
        String changedFingerprint = MarketplaceOrderRequestFingerprint.calculate(
                changedOrder.tenantId(), changedOrder.buyerId(), changedOrder.currency(), changedOrder.lines());
        assertThrows(MarketplaceOrderIdempotencyConflictException.class,
                () -> repository.createOrGet("tenant-a", "checkout-key", changedFingerprint, changedOrder));
    }

    @Test
    void configuredLineReferenceRoundTripsAndParticipatesInOrderFingerprint() {
        MarketplaceOrderLine configuredLine = new MarketplaceOrderLine(
                "configured-line", "product-1", "offering-1", "seller-1", "Configured item",
                new BigDecimal("1"), "EA", new BigDecimal("15000"), "IDR", "configuration-immutable-42");
        MarketplaceOrder proposed = MarketplaceOrder.create(UUID.randomUUID(), "tenant-a", "buyer-a",
                List.of(configuredLine), "IDR", Instant.parse("2026-12-25T00:00:00Z"));
        String fingerprint = MarketplaceOrderRequestFingerprint.calculate(
                proposed.tenantId(), proposed.buyerId(), proposed.currency(), proposed.lines());

        repository.createOrGet("tenant-a", "configured-order-key", fingerprint, proposed);
        MarketplaceOrder loaded = repository.findByTenantAndId("tenant-a", proposed.id()).orElseThrow();

        assertEquals("configuration-immutable-42", loaded.lines().getFirst().configurationRef());

        MarketplaceOrderLine changedLine = new MarketplaceOrderLine(
                "configured-line", "product-1", "offering-1", "seller-1", "Configured item",
                new BigDecimal("1"), "EA", new BigDecimal("15000"), "IDR", "configuration-immutable-43");
        MarketplaceOrder changed = MarketplaceOrder.create(UUID.randomUUID(), "tenant-a", "buyer-a",
                List.of(changedLine), "IDR", Instant.parse("2026-12-25T00:00:00Z"));
        String changedFingerprint = MarketplaceOrderRequestFingerprint.calculate(
                changed.tenantId(), changed.buyerId(), changed.currency(), changed.lines());
        assertThrows(MarketplaceOrderIdempotencyConflictException.class,
                () -> repository.createOrGet("tenant-a", "configured-order-key", changedFingerprint, changed));
    }

    @Test
    void checkoutReferencesRoundTripAndAreBoundToIdempotencyFingerprint() {
        UUID plannedId = UUID.randomUUID();
        MarketplaceOrder proposed = MarketplaceOrder.createForCheckout(
                plannedId, "tenant-a", "buyer-a", List.of(line("checkout-line")), "IDR",
                Instant.parse("2026-12-25T00:00:00Z"), "quote-42", "reservation-84");
        String fingerprint = MarketplaceOrderRequestFingerprint.calculate(
                proposed.tenantId(), proposed.buyerId(), proposed.currency(), proposed.lines(),
                proposed.pricingQuoteId(), proposed.inventoryReservationId());

        MarketplaceOrder created = repository.createOrGet(
                "tenant-a", "checkout-order-key", fingerprint, proposed);
        MarketplaceOrder loaded = repository.findByTenantAndId("tenant-a", plannedId).orElseThrow();

        assertEquals(plannedId, created.id());
        assertEquals("quote-42", loaded.pricingQuoteId());
        assertEquals("reservation-84", loaded.inventoryReservationId());

        MarketplaceOrder changedReference = MarketplaceOrder.createForCheckout(
                UUID.randomUUID(), "tenant-a", "buyer-a", List.of(line("checkout-line")), "IDR",
                Instant.parse("2026-12-25T00:00:00Z"), "quote-43", "reservation-84");
        String changedFingerprint = MarketplaceOrderRequestFingerprint.calculate(
                changedReference.tenantId(), changedReference.buyerId(), changedReference.currency(),
                changedReference.lines(), changedReference.pricingQuoteId(), changedReference.inventoryReservationId());
        assertThrows(MarketplaceOrderIdempotencyConflictException.class,
                () -> repository.createOrGet("tenant-a", "checkout-order-key", changedFingerprint, changedReference));
    }

    private static MarketplaceOrder order() {
        return MarketplaceOrder.create(UUID.randomUUID(), "tenant-a", "buyer-a",
                List.of(line("line-1")), "IDR", Instant.parse("2026-12-25T00:00:00Z"));
    }

    private static MarketplaceOrderLine line(String id) {
        return new MarketplaceOrderLine(id, "product-1", "offering-1", "seller-1",
                "Fresh produce", new BigDecimal("2.000"), "kg",
                new BigDecimal("12500.00"), "IDR");
    }
}
