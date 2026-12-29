package tech.kayys.numou.commerce.marketplace.infrastructure.persistence;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tech.kayys.numou.commerce.marketplace.domain.MarketplaceCart;
import tech.kayys.numou.commerce.marketplace.domain.MarketplaceCartLine;
import tech.kayys.numou.commerce.marketplace.domain.MarketplaceCartStatus;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@Testcontainers(disabledWithoutDocker = true)
class JdbcMarketplaceCartRepositoryTest {
    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    private JdbcMarketplaceCartRepository repository;

    @BeforeEach
    void setUp() {
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setURL(POSTGRES.getJdbcUrl());
        ds.setUser(POSTGRES.getUsername());
        ds.setPassword(POSTGRES.getPassword());
        Flyway.configure().dataSource(ds).locations("classpath:db/migration").load().migrate();
        repository = new JdbcMarketplaceCartRepository(ds);
    }

    @Test
    void persistsCartAndConfigurationReferencesWithTenantBuyerScope() {
        MarketplaceCart base = cart(List.of(
                new MarketplaceCartLine(UUID.randomUUID(), "offering-a", "seller-a",
                        "quote-a", 2, "configuration-immutable-42")));
        MarketplaceCart cart = new MarketplaceCart(base.id(), base.tenantId(), base.buyerPartyId(),
                base.lines(), MarketplaceCartStatus.CHECKOUT_PENDING, base.createdAt(), base.updatedAt(), "checkout-key-42");
        repository.save(cart);

        MarketplaceCart loaded = repository.findByTenantBuyerAndId(
                "tenant-a", "buyer-a", cart.id()).orElseThrow();

        assertEquals(cart, loaded);
        assertEquals("configuration-immutable-42", loaded.lines().getFirst().configurationRef());
        assertEquals("checkout-key-42", loaded.checkoutIdempotencyKey());
        assertTrue(repository.findByTenantBuyerAndId("tenant-b", "buyer-a", cart.id()).isEmpty());
        assertTrue(repository.findByTenantBuyerAndId("tenant-a", "buyer-b", cart.id()).isEmpty());
    }

    @Test
    void checkoutIdempotencyKeyIsUniqueWithinTenantAndBuyer() {
        MarketplaceCart first = new MarketplaceCart(UUID.randomUUID(), "tenant-a", "buyer-a",
                List.of(new MarketplaceCartLine(UUID.randomUUID(), "offering-a", "seller-a", "quote-a", 1)),
                MarketplaceCartStatus.CHECKOUT_PENDING, Instant.parse("2026-12-29T12:00:00Z"),
                Instant.parse("2026-12-29T12:00:00Z"), "same-checkout-key");
        MarketplaceCart second = new MarketplaceCart(UUID.randomUUID(), "tenant-a", "buyer-a",
                List.of(new MarketplaceCartLine(UUID.randomUUID(), "offering-b", "seller-b", "quote-b", 1)),
                MarketplaceCartStatus.CHECKOUT_PENDING, Instant.parse("2026-12-29T12:00:00Z"),
                Instant.parse("2026-12-29T12:00:00Z"), "same-checkout-key");
        repository.save(first);
        assertThrows(MarketplacePersistenceException.class, () -> repository.save(second));
    }

    @Test
    void updatesHeaderAndLinesAtomicallyWithOptimisticTimestampCas() {
        MarketplaceCart initial = cart(List.of(new MarketplaceCartLine(
                UUID.randomUUID(), "offering-a", "seller-a", "quote-a", 1, "configuration-1")));
        repository.save(initial);
        MarketplaceCart loaded = repository.findByTenantBuyerAndId(
                "tenant-a", "buyer-a", initial.id()).orElseThrow();

        MarketplaceCart changed = loaded.changeQuantity(
                loaded.lines().getFirst().listingId(), 3, loaded.updatedAt().plusNanos(1_000));
        repository.save(changed, loaded.updatedAt());

        MarketplaceCart stale = loaded.changeQuantity(
                loaded.lines().getFirst().listingId(), 9, loaded.updatedAt().plusNanos(2_000));
        assertThrows(MarketplaceOptimisticLockException.class,
                () -> repository.save(stale, loaded.updatedAt()));

        MarketplaceCart current = repository.findByTenantBuyerAndId(
                "tenant-a", "buyer-a", initial.id()).orElseThrow();
        assertEquals(3, current.lines().getFirst().quantity());
        assertEquals("configuration-1", current.lines().getFirst().configurationRef());
    }

    @Test
    void failedLineInsertRollsBackNewCartHeader() {
        String tooLongOffering = "o".repeat(201);
        MarketplaceCart invalid = cart(List.of(new MarketplaceCartLine(
                UUID.randomUUID(), tooLongOffering, "seller-a", "quote-a", 1)));
        assertThrows(MarketplacePersistenceException.class, () -> repository.save(invalid));
        assertTrue(repository.findByTenantBuyerAndId("tenant-a", "buyer-a", invalid.id()).isEmpty());
    }

    private static MarketplaceCart cart(List<MarketplaceCartLine> lines) {
        Instant now = Instant.parse("2026-12-29T12:00:00Z");
        return new MarketplaceCart(UUID.randomUUID(), "tenant-a", "buyer-a", lines,
                MarketplaceCartStatus.ACTIVE, now, now);
    }
}
