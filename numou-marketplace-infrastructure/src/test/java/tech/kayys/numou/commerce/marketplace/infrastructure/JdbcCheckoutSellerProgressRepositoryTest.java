package tech.kayys.numou.commerce.marketplace.infrastructure;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.postgresql.ds.PGSimpleDataSource;

import tech.kayys.numou.commerce.marketplace.application.port.CheckoutAttemptLeaseRepository;
import tech.kayys.numou.commerce.marketplace.domain.CheckoutAttempt;
import tech.kayys.numou.commerce.marketplace.domain.CheckoutAttemptStatus;
import tech.kayys.numou.commerce.marketplace.domain.CheckoutSellerProgress;
import tech.kayys.numou.commerce.marketplace.domain.CheckoutSellerProgressStatus;
import tech.kayys.numou.commerce.marketplace.infrastructure.persistence.JdbcCheckoutAttemptLeaseRepository;
import tech.kayys.numou.commerce.marketplace.infrastructure.persistence.JdbcCheckoutSellerProgressRepository;
import tech.kayys.numou.commerce.marketplace.infrastructure.persistence.MarketplaceOptimisticLockException;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@Testcontainers(disabledWithoutDocker = true)
class JdbcCheckoutSellerProgressRepositoryTest {
    @Container
    private static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>("postgres:16-alpine");

    private static DataSource dataSource;
    private JdbcCheckoutSellerProgressRepository progress;
    private JdbcCheckoutAttemptLeaseRepository leases;

    @BeforeAll
    static void migrate() {
        PGSimpleDataSource source = new PGSimpleDataSource();
        source.setURL(POSTGRES.getJdbcUrl());
        source.setUser(POSTGRES.getUsername());
        source.setPassword(POSTGRES.getPassword());
        dataSource = source;
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
    }

    @BeforeEach
    void clean() throws Exception {
        try (Connection c = dataSource.getConnection(); Statement s = c.createStatement()) {
            s.execute("TRUNCATE marketplace_checkout_seller_progress, marketplace_checkout_attempt CASCADE");
        }
        progress = new JdbcCheckoutSellerProgressRepository(dataSource);
        leases = new JdbcCheckoutAttemptLeaseRepository(dataSource);
    }

    @Test
    void createsAndReplaysTenantScopedSellerCheckpointWithoutOverwritingIt() {
        Instant now = Instant.now();
        CheckoutAttempt attempt = attempt("tenant-a", "buyer-a", now);
        JdbcCheckoutSellerProgressRepository repository = progress;
        createAttempt(attempt);
        UUID sellerOrderId = UUID.randomUUID();
        CheckoutSellerProgress proposed = quoted(attempt, sellerOrderId, "quote-1", now);

        var created = repository.createOrLoad(proposed);
        var replay = repository.createOrLoad(quoted(attempt, sellerOrderId, "quote-1", now.plusSeconds(1)));

        assertEquals(proposed.id(), created.id());
        assertEquals(created.id(), replay.id());
        assertEquals(0, replay.version());
        assertTrue(repository.find("tenant-b", attempt.id(), proposed.sellerOrderId()).isEmpty());
        assertEquals(1, repository.findByAttempt("tenant-a", attempt.id()).size());

        var conflicting = new CheckoutSellerProgress(UUID.randomUUID(), "tenant-a", attempt.id(),
                attempt.cartId(), proposed.sellerOrderId(), "seller-a", "different-quote", null,
                CheckoutSellerProgressStatus.QUOTED, 0, now, now);
        assertThrows(IllegalStateException.class, () -> repository.createOrLoad(conflicting));
    }

    @Test
    void checkpointsReservationAndOrderOnlyUnderCurrentLease() {
        Instant now = Instant.now();
        CheckoutAttempt attempt = attempt("tenant-a", "buyer-a", now);
        createAttempt(attempt);
        var claim = leases.claimAttempt("worker-a", "tenant-a", attempt.id(),
                now.plusSeconds(1), now.plusSeconds(31), 3).orElseThrow();
        var quoted = progress.createOrLoad(quoted(attempt, UUID.randomUUID(), "quote-1", now));
        var reserved = quoted.reserved("reservation-1", now.plusSeconds(2));
        progress.saveUnderLease(reserved, quoted.version(), claim.leaseToken(), now.plusSeconds(3));
        var orderCreated = reserved.orderCreated(now.plusSeconds(4));
        progress.saveUnderLease(orderCreated, reserved.version(), claim.leaseToken(), now.plusSeconds(5));

        var stored = progress.find("tenant-a", attempt.id(), quoted.sellerOrderId()).orElseThrow();
        assertEquals(CheckoutSellerProgressStatus.ORDER_CREATED, stored.status());
        assertEquals("reservation-1", stored.inventoryReservationId());
        assertEquals(2, stored.version());
    }

    @Test
    void expiredOrReclaimedWorkerCannotAdvanceSellerCheckpoint() {
        Instant now = Instant.now();
        CheckoutAttempt attempt = attempt("tenant-a", "buyer-a", now);
        createAttempt(attempt);
        var first = leases.claimAttempt("worker-a", "tenant-a", attempt.id(),
                now, now.plusSeconds(10), 3).orElseThrow();
        var quoted = progress.createOrLoad(quoted(attempt, UUID.randomUUID(), "quote-1", now));
        var reserved = quoted.reserved("reservation-1", now.plusSeconds(1));

        assertThrows(MarketplaceOptimisticLockException.class,
                () -> progress.saveUnderLease(reserved, quoted.version(),
                        first.leaseToken(), now.plusSeconds(11)));

        var second = leases.claimAttempt("worker-b", "tenant-a", attempt.id(),
                now.plusSeconds(11), now.plusSeconds(31), 3).orElseThrow();
        assertNotEquals(first.leaseToken(), second.leaseToken());
        assertThrows(MarketplaceOptimisticLockException.class,
                () -> progress.saveUnderLease(reserved, quoted.version(),
                        first.leaseToken(), now.plusSeconds(12)));
        progress.saveUnderLease(reserved, quoted.version(),
                second.leaseToken(), now.plusSeconds(13));
    }

    private void createAttempt(CheckoutAttempt attempt) {
        new tech.kayys.numou.commerce.marketplace.infrastructure.persistence.JdbcCheckoutAttemptRepository(dataSource)
                .createOrLoad(attempt);
    }

    private static CheckoutAttempt attempt(String tenant, String buyer, Instant now) {
        return new CheckoutAttempt(UUID.randomUUID(), tenant, buyer, UUID.randomUUID(), "key-" + UUID.randomUUID(),
                "{\"cart\":\"snapshot\"}", CheckoutAttemptStatus.STARTED, 0,
                null, null, null, now, now);
    }

    private static CheckoutSellerProgress quoted(CheckoutAttempt attempt, UUID sellerOrderId, String quoteId, Instant now) {
        return new CheckoutSellerProgress(UUID.randomUUID(), attempt.tenantId(), attempt.id(),
                attempt.cartId(), sellerOrderId, "seller-a", quoteId, null,
                CheckoutSellerProgressStatus.QUOTED, 0, now, now);
    }
}
