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
import tech.kayys.numou.commerce.marketplace.infrastructure.persistence.JdbcCheckoutAttemptLeaseRepository;
import tech.kayys.numou.commerce.marketplace.infrastructure.persistence.JdbcCheckoutAttemptRepository;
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
class CheckoutAttemptOutboxIntegrationTest {
    @Container
    private static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>("postgres:16-alpine");

    private static DataSource dataSource;
    private JdbcCheckoutAttemptRepository attempts;
    private JdbcCheckoutAttemptLeaseRepository leases;
    private JdbcMarketplaceOutboxStore outbox;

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
            s.execute("TRUNCATE marketplace_outbox, marketplace_checkout_attempt CASCADE");
        }
        attempts = new JdbcCheckoutAttemptRepository(dataSource);
        leases = new JdbcCheckoutAttemptLeaseRepository(dataSource);
        outbox = new JdbcMarketplaceOutboxStore(dataSource);
    }

    @Test
    void appendsStartedOrdersCreatedAndCompletedEventsWithAttemptTransitions() throws Exception {
        Instant now = Instant.parse("2026-12-29T14:00:00Z");
        CheckoutAttempt created = attempt(now);
        attempts.createOrLoad(created);
        attempts.createOrLoad(created);
        assertEquals(1, countEvents(created.id()), "idempotent create-or-load must not duplicate STARTED");

        var claim = leases.claimAttempt("worker-a", created.tenantId(), created.id(),
                now.plusSeconds(1), now.plusSeconds(31), 3).orElseThrow();
        CheckoutAttempt ordersCreated = claim.attempt().ordersCreated(now.plusSeconds(2));
        leases.saveUnderLease(ordersCreated, claim.attempt().version(),
                claim.leaseToken(), now.plusSeconds(3));

        CheckoutAttempt completed = ordersCreated.complete("{\"sellerOrders\":[]}", now.plusSeconds(4));
        leases.saveUnderLease(completed, ordersCreated.version(), claim.leaseToken(), now.plusSeconds(5));

        assertEquals(List.of(
                "marketplace.checkout-attempt.started.v1",
                "marketplace.checkout-attempt.orders-created.v1",
                "marketplace.checkout-attempt.completed.v1"), eventTypes(created.id()));
        assertEquals(3, countEvents(created.id()));
    }

    @Test
    void failedRetryEmitsFailedAndRetriedEvents() throws Exception {
        Instant now = Instant.parse("2026-12-29T14:10:00Z");
        CheckoutAttempt created = attempt(now);
        attempts.createOrLoad(created);
        var first = leases.claimAttempt("worker-a", created.tenantId(), created.id(),
                now.plusSeconds(1), now.plusSeconds(31), 3).orElseThrow();

        CheckoutAttempt failed = first.attempt().fail(
                "CHECKOUT_EXECUTION_FAILED", "downstream unavailable", now.plusSeconds(2));
        leases.saveUnderLease(failed, first.attempt().version(), first.leaseToken(), now.plusSeconds(3));
        assertTrue(leases.release(created.id(), created.tenantId(), first.leaseToken()));

        var retry = leases.claimAttempt("worker-b", created.tenantId(), created.id(),
                now.plusSeconds(4), now.plusSeconds(34), 3).orElseThrow();

        assertEquals(CheckoutAttemptStatus.STARTED, retry.attempt().status());
        assertEquals(2, retry.attempt().version());
        assertEquals(List.of(
                "marketplace.checkout-attempt.started.v1",
                "marketplace.checkout-attempt.failed.v1",
                "marketplace.checkout-attempt.retried.v1"), eventTypes(created.id()));
    }

    @Test
    void failedOutboxAppendRollsBackAttemptStateUpdate() throws Exception {
        Instant now = Instant.parse("2026-12-29T14:20:00Z");
        CheckoutAttempt created = attempt(now);
        attempts.createOrLoad(created);
        var claim = leases.claimAttempt("worker-a", created.tenantId(), created.id(),
                now.plusSeconds(1), now.plusSeconds(31), 3).orElseThrow();
        CheckoutAttempt ordersCreated = claim.attempt().ordersCreated(now.plusSeconds(2));
        MarketplaceOutboxEvent duplicate = CheckoutAttemptOutboxEventFactory.changed(ordersCreated);
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            outbox.append(c, duplicate);
            c.commit();
        }

        assertThrows(IllegalStateException.class, () -> leases.saveUnderLease(
                ordersCreated, claim.attempt().version(), claim.leaseToken(), now.plusSeconds(3)));

        try (Connection c = dataSource.getConnection(); PreparedStatement delete = c.prepareStatement(
                "DELETE FROM marketplace_outbox WHERE event_id = ?")) {
            delete.setObject(1, duplicate.eventId());
            delete.executeUpdate();
        }
        CheckoutAttempt unchanged = attempts.findByTenantAndIdempotencyKey(
                created.tenantId(), created.buyerPartyId(), created.idempotencyKey()).orElseThrow();
        assertEquals(CheckoutAttemptStatus.STARTED, unchanged.status());
        assertEquals(0, unchanged.version());
        assertEquals(List.of("marketplace.checkout-attempt.started.v1"), eventTypes(created.id()));
    }

    private static CheckoutAttempt attempt(Instant now) {
        return new CheckoutAttempt(UUID.randomUUID(), "tenant-a", "buyer-a", UUID.randomUUID(),
                "key-" + UUID.randomUUID(), "{\"cart\":\"snapshot\"}",
                CheckoutAttemptStatus.STARTED, 0, null, null, null, now, now);
    }

    private List<String> eventTypes(UUID attemptId) throws Exception {
        try (Connection c = dataSource.getConnection(); PreparedStatement s = c.prepareStatement("""
                SELECT event_type FROM marketplace_outbox
                WHERE aggregate_type = 'marketplace-checkout-attempt' AND aggregate_id = ?
                ORDER BY occurred_at, event_type
                """)) {
            s.setString(1, attemptId.toString());
            try (ResultSet r = s.executeQuery()) {
                java.util.ArrayList<String> types = new java.util.ArrayList<>();
                while (r.next()) types.add(r.getString(1));
                return List.copyOf(types);
            }
        }
    }

    private int countEvents(UUID attemptId) throws Exception {
        try (Connection c = dataSource.getConnection(); PreparedStatement s = c.prepareStatement("""
                SELECT count(*) FROM marketplace_outbox
                WHERE aggregate_type = 'marketplace-checkout-attempt' AND aggregate_id = ?
                """)) {
            s.setString(1, attemptId.toString());
            try (ResultSet r = s.executeQuery()) { r.next(); return r.getInt(1); }
        }
    }
}
