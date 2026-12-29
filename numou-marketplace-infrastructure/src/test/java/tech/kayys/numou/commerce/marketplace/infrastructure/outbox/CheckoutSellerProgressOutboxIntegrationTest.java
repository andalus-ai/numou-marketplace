package tech.kayys.numou.commerce.marketplace.infrastructure.outbox;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tech.kayys.numou.commerce.marketplace.domain.CheckoutAttempt;
import tech.kayys.numou.commerce.marketplace.domain.CheckoutAttemptStatus;
import tech.kayys.numou.commerce.marketplace.domain.CheckoutSellerProgress;
import tech.kayys.numou.commerce.marketplace.domain.CheckoutSellerProgressStatus;
import tech.kayys.numou.commerce.marketplace.infrastructure.persistence.JdbcCheckoutAttemptLeaseRepository;
import tech.kayys.numou.commerce.marketplace.infrastructure.persistence.JdbcCheckoutAttemptRepository;
import tech.kayys.numou.commerce.marketplace.infrastructure.persistence.JdbcCheckoutSellerProgressRepository;
import tech.kayys.numou.commerce.marketplace.infrastructure.persistence.MarketplaceOptimisticLockException;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@Testcontainers(disabledWithoutDocker = true)
class CheckoutSellerProgressOutboxIntegrationTest {
    @Container
    private static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>("postgres:16-alpine");

    private static DataSource dataSource;
    private JdbcCheckoutAttemptRepository attempts;
    private JdbcCheckoutAttemptLeaseRepository leases;
    private JdbcCheckoutSellerProgressRepository progress;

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
            s.execute("TRUNCATE marketplace_outbox, marketplace_checkout_seller_progress, marketplace_checkout_attempt CASCADE");
        }
        attempts = new JdbcCheckoutAttemptRepository(dataSource);
        leases = new JdbcCheckoutAttemptLeaseRepository(dataSource);
        progress = new JdbcCheckoutSellerProgressRepository(dataSource);
    }

    @Test
    void emitsQuotedReservedAndOrderCreatedEventsOncePerCheckpoint() throws Exception {
        Instant now = Instant.parse("2026-12-29T15:00:00Z");
        CheckoutAttempt attempt = attempt(now);
        attempts.createOrLoad(attempt);
        var claim = leases.claimAttempt("worker-a", attempt.tenantId(), attempt.id(),
                now.plusSeconds(1), now.plusSeconds(31), 3).orElseThrow();
        CheckoutSellerProgress quoted = quoted(attempt, now.plusSeconds(2));

        CheckoutSellerProgress created = progress.createOrLoad(quoted);
        progress.createOrLoad(quoted);
        assertEquals(1, countEvents(quoted.id()), "replaying checkpoint creation must not duplicate QUOTED");

        CheckoutSellerProgress reserved = created.reserved("reservation-1", now.plusSeconds(3));
        progress.saveUnderLease(reserved, created.version(), claim.leaseToken(), now.plusSeconds(4));
        CheckoutSellerProgress orderCreated = reserved.orderCreated(now.plusSeconds(5));
        progress.saveUnderLease(orderCreated, reserved.version(), claim.leaseToken(), now.plusSeconds(6));

        assertEquals(List.of(
                "marketplace.checkout-seller-progress.quoted.v1",
                "marketplace.checkout-seller-progress.reserved.v1",
                "marketplace.checkout-seller-progress.order-created.v1"), eventTypes(quoted.id()));
        assertEquals(3, countEvents(quoted.id()));
    }

    @Test
    void staleLeaseCannotAppendSellerProgressEvent() throws Exception {
        Instant now = Instant.parse("2026-12-29T15:10:00Z");
        CheckoutAttempt attempt = attempt(now);
        attempts.createOrLoad(attempt);
        var claim = leases.claimAttempt("worker-a", attempt.tenantId(), attempt.id(),
                now, now.plusSeconds(10), 3).orElseThrow();
        CheckoutSellerProgress quoted = progress.createOrLoad(quoted(attempt, now));
        CheckoutSellerProgress reserved = quoted.reserved("reservation-1", now.plusSeconds(1));

        assertThrows(MarketplaceOptimisticLockException.class,
                () -> progress.saveUnderLease(reserved, quoted.version(),
                        claim.leaseToken(), now.plusSeconds(11)));

        assertEquals(CheckoutSellerProgressStatus.QUOTED,
                progress.find("tenant-a", attempt.id(), quoted.sellerOrderId()).orElseThrow().status());
        assertEquals(List.of("marketplace.checkout-seller-progress.quoted.v1"), eventTypes(quoted.id()));
    }

    private static CheckoutAttempt attempt(Instant now) {
        return new CheckoutAttempt(UUID.randomUUID(), "tenant-a", "buyer-a", UUID.randomUUID(),
                "key-" + UUID.randomUUID(), "{\"cart\":\"snapshot\"}",
                CheckoutAttemptStatus.STARTED, 0, null, null, null, now, now);
    }

    private static CheckoutSellerProgress quoted(CheckoutAttempt attempt, Instant now) {
        return new CheckoutSellerProgress(UUID.randomUUID(), attempt.tenantId(), attempt.id(),
                attempt.cartId(), UUID.randomUUID(), "seller-a", "quote-a", null,
                CheckoutSellerProgressStatus.QUOTED, 0, now, now);
    }

    private List<String> eventTypes(UUID progressId) throws Exception {
        try (Connection c = dataSource.getConnection(); PreparedStatement s = c.prepareStatement("""
                SELECT event_type FROM marketplace_outbox
                WHERE aggregate_type = 'marketplace-checkout-seller-progress' AND aggregate_id = ?
                ORDER BY occurred_at, event_type
                """)) {
            s.setString(1, progressId.toString());
            try (ResultSet r = s.executeQuery()) {
                java.util.ArrayList<String> types = new java.util.ArrayList<>();
                while (r.next()) types.add(r.getString(1));
                return List.copyOf(types);
            }
        }
    }

    private int countEvents(UUID progressId) throws Exception {
        try (Connection c = dataSource.getConnection(); PreparedStatement s = c.prepareStatement("""
                SELECT count(*) FROM marketplace_outbox
                WHERE aggregate_type = 'marketplace-checkout-seller-progress' AND aggregate_id = ?
                """)) {
            s.setString(1, progressId.toString());
            try (ResultSet r = s.executeQuery()) { r.next(); return r.getInt(1); }
        }
    }
}
