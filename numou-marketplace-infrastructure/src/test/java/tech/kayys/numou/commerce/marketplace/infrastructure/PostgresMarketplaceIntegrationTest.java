package tech.kayys.numou.commerce.marketplace.infrastructure;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.containers.PostgreSQLContainer;
import org.postgresql.ds.PGSimpleDataSource;

import tech.kayys.numou.commerce.marketplace.infrastructure.outbox.*;
import tech.kayys.numou.commerce.marketplace.application.port.CheckoutAttemptLeaseRepository;
import tech.kayys.numou.commerce.marketplace.infrastructure.discovery.JdbcMarketplaceDiscoveryProjectionConsumer;
import tech.kayys.numou.commerce.marketplace.infrastructure.persistence.*;

import javax.sql.DataSource;
import java.sql.*;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

@Testcontainers(disabledWithoutDocker = true)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PostgresMarketplaceIntegrationTest {
    @Container
    private static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>("postgres:16-alpine");

    private DataSource dataSource;
    private JdbcMarketplaceOutboxStore outbox;
    private JdbcMarketplaceTransaction transactions;

    @BeforeAll
    void migrateSchema() throws Exception {
        PGSimpleDataSource source = new PGSimpleDataSource();
        source.setURL(POSTGRES.getJdbcUrl());
        source.setUser(POSTGRES.getUsername());
        source.setPassword(POSTGRES.getPassword());
        dataSource = source;
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        outbox = new JdbcMarketplaceOutboxStore(dataSource);
        transactions = new JdbcMarketplaceTransaction(dataSource);
    }

    @BeforeEach
    void cleanDatabase() throws SQLException {
        try (Connection c = dataSource.getConnection(); Statement s = c.createStatement()) {
            s.execute("TRUNCATE marketplace_inbox, marketplace_checkout_attempt, marketplace_listing_search, marketplace_outbox, marketplace_listing, marketplace_storefront CASCADE");
        }
    }

    @Test
    void aggregateAndOutboxCommitAtomicallyAndRollbackTogether() throws SQLException {
        UUID listingId = seedListing("tenant-a", "seller-a", "DRAFT");
        Instant oldUpdatedAt = Instant.parse("2026-01-01T00:00:00Z");
        Instant changedAt = oldUpdatedAt.plusSeconds(60);
        MarketplaceOutboxEvent event = event("tenant-a", "marketplace-listing", listingId.toString(),
                "marketplace.listing.published.v1");

        assertThrows(IllegalStateException.class, () -> transactions.execute(connection -> {
            updateListing(connection, listingId, "tenant-a", oldUpdatedAt, "PUBLISHED", changedAt);
            outbox.append(connection, event);
            throw new IllegalStateException("force rollback after both writes");
        }));
        assertEquals("DRAFT", listingStatus(listingId));
        assertEquals(0, outboxCount());

        transactions.execute(connection -> {
            updateListing(connection, listingId, "tenant-a", oldUpdatedAt, "PUBLISHED", changedAt);
            outbox.append(connection, event);
            return null;
        });
        assertEquals("PUBLISHED", listingStatus(listingId));
        assertEquals(1, outboxCount());
    }

    @Test
    void concurrentWorkersNeverLeaseTheSameEvent() throws Exception {
        try (Connection c = dataSource.getConnection()) {
            outbox.append(c, event("tenant-a", "marketplace-listing", UUID.randomUUID().toString(),
                    "marketplace.listing.published.v1"));
        }
        ExecutorService workers = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Callable<List<JdbcMarketplaceOutboxStore.ClaimedEvent>> claim = () -> {
                ready.countDown();
                assertTrue(start.await(5, TimeUnit.SECONDS));
                return outbox.claim(1, Instant.now().plusSeconds(5), Duration.ofMinutes(1));
            };
            Future<List<JdbcMarketplaceOutboxStore.ClaimedEvent>> first = workers.submit(claim);
            Future<List<JdbcMarketplaceOutboxStore.ClaimedEvent>> second = workers.submit(claim);
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();
            List<JdbcMarketplaceOutboxStore.ClaimedEvent> a = first.get(10, TimeUnit.SECONDS);
            List<JdbcMarketplaceOutboxStore.ClaimedEvent> b = second.get(10, TimeUnit.SECONDS);
            assertEquals(1, a.size() + b.size());
            assertNotEquals(a.isEmpty(), b.isEmpty());
        } finally {
            workers.shutdownNow();
        }
    }

    @Test
    void expiredLeaseCanBeRecoveredAndOldTokenCannotCompleteIt() throws SQLException {
        UUID listingId = UUID.randomUUID();
        try (Connection c = dataSource.getConnection()) {
            outbox.append(c, event("tenant-a", "marketplace-listing", listingId.toString(),
                    "marketplace.listing.published.v1"));
        }
        Instant now = Instant.now().plusSeconds(5);
        var first = outbox.claim(1, now, Duration.ofSeconds(30)).getFirst();
        var recovered = outbox.claim(1, now.plusSeconds(31), Duration.ofSeconds(30)).getFirst();
        assertNotEquals(first.leaseToken(), recovered.leaseToken());
        assertFalse(outbox.markPublished(first.eventId(), first.leaseToken(), now.plusSeconds(32)));
        assertTrue(outbox.markPublished(recovered.eventId(), recovered.leaseToken(), now.plusSeconds(32)));
    }

    @Test
    void failedEventWaitsForRetryTimeAndIncrementsAttempts() throws SQLException {
        UUID listingId = UUID.randomUUID();
        try (Connection c = dataSource.getConnection()) {
            outbox.append(c, event("tenant-a", "marketplace-listing", listingId.toString(),
                    "marketplace.listing.published.v1"));
        }
        Instant now = Instant.now().plusSeconds(5);
        var claimed = outbox.claim(1, now, Duration.ofMinutes(1)).getFirst();
        Instant retryAt = now.plusSeconds(120);
        assertTrue(outbox.markFailed(claimed.eventId(), claimed.leaseToken(), retryAt, "temporary broker outage"));
        assertTrue(outbox.claim(1, now.plusSeconds(60), Duration.ofMinutes(1)).isEmpty());
        var retried = outbox.claim(1, retryAt.plusSeconds(1), Duration.ofMinutes(1)).getFirst();
        assertEquals(1, retried.attempts());
    }

    @Test
    void projectionRequiresPublishedListingActiveStorefrontAndMatchingTenant() throws SQLException {
        UUID storefrontId = seedStorefront("tenant-a", "seller-a", "ACTIVE");
        UUID listingId = seedListing("tenant-a", "seller-a", "PUBLISHED");
        JdbcMarketplaceDiscoveryProjectionConsumer projection =
                new JdbcMarketplaceDiscoveryProjectionConsumer(dataSource);

        projection.publish(claimed("tenant-a", storefrontId, "marketplace.storefront.activated.v1"));
        assertEquals(1, projectionCount("tenant-a", listingId));

        projection.publish(claimed("tenant-b", listingId, "marketplace.listing.published.v1"));
        assertEquals(1, projectionCount("tenant-a", listingId));
        assertEquals(0, projectionCount("tenant-b", listingId));

        try (Connection c = dataSource.getConnection(); PreparedStatement s = c.prepareStatement(
                "UPDATE marketplace_storefront SET status='SUSPENDED' WHERE tenant_id='tenant-a' AND id=?")) {
            s.setObject(1, storefrontId);
            s.executeUpdate();
        }
        projection.publish(claimed("tenant-a", storefrontId, "marketplace.storefront.suspended.v1"));
        assertEquals(0, projectionCount("tenant-a", listingId));
    }


    @Test
    void checkoutAttemptCreationIsIdempotentAndTenantScoped() throws Exception {
        JdbcCheckoutAttemptRepository attempts = new JdbcCheckoutAttemptRepository(dataSource);
        Instant now = Instant.now();
        UUID cartId = UUID.randomUUID();
        var first = checkoutAttempt("tenant-a", "buyer-a", cartId, "checkout-1", now);
        var created = attempts.createOrLoad(first);
        var replay = attempts.createOrLoad(checkoutAttempt("tenant-a", "buyer-a", cartId,
                "checkout-1", now.plusSeconds(1)));

        assertEquals(first.id(), created.id());
        assertEquals(first.id(), replay.id());
        assertEquals(0, replay.version());
        assertEquals(first.checkoutPlanJson(), replay.checkoutPlanJson());
        assertTrue(attempts.findByTenantAndIdempotencyKey("tenant-a", "buyer-a", "checkout-1").isPresent());
        assertTrue(attempts.findByTenantAndIdempotencyKey("tenant-b", "buyer-a", "checkout-1").isEmpty());
        assertThrows(IllegalStateException.class, () -> attempts.createOrLoad(
                checkoutAttempt("tenant-a", "buyer-a", UUID.randomUUID(), "checkout-1", now)));
    }

    @Test
    void checkoutAttemptUsesOptimisticVersionAndPersistsProgress() throws Exception {
        JdbcCheckoutAttemptRepository attempts = new JdbcCheckoutAttemptRepository(dataSource);
        Instant now = Instant.now();
        var created = attempts.createOrLoad(checkoutAttempt(
                "tenant-a", "buyer-a", UUID.randomUUID(), "checkout-2", now));
        var ordersCreated = created.ordersCreated(now.plusSeconds(1));
        attempts.save(ordersCreated, created.version());

        var completed = ordersCreated.complete("{\"sellerOrders\":[]}", now.plusSeconds(2));
        attempts.save(completed, ordersCreated.version());
        assertEquals("COMPLETED", attempts.findByTenantAndIdempotencyKey(
                "tenant-a", "buyer-a", "checkout-2").orElseThrow().status().name());

        assertThrows(MarketplaceOptimisticLockException.class,
                () -> attempts.save(ordersCreated, created.version()));
    }


    @Test
    void checkoutLeaseSerializesWorkersAndFencesStaleLifecycleWrites() throws Exception {
        JdbcCheckoutAttemptRepository attempts = new JdbcCheckoutAttemptRepository(dataSource);
        JdbcCheckoutAttemptLeaseRepository leases = new JdbcCheckoutAttemptLeaseRepository(dataSource);
        Instant now = Instant.now();
        var created = attempts.createOrLoad(checkoutAttempt(
                "tenant-a", "buyer-a", UUID.randomUUID(), "checkout-lease-1", now));

        var first = leases.claimAttempt("worker-a", "tenant-a", created.id(),
                now.plusSeconds(1), now.plusSeconds(31), 3).orElseThrow();
        assertTrue(leases.claimAttempt("worker-b", "tenant-a", created.id(),
                now.plusSeconds(2), now.plusSeconds(32), 3).isEmpty());

        var ordersCreated = first.attempt().ordersCreated(now.plusSeconds(3));
        leases.saveUnderLease(ordersCreated, first.attempt().version(), first.leaseToken(), now.plusSeconds(4));
        assertTrue(leases.release(created.id(), "tenant-a", first.leaseToken()));

        var second = leases.claimAttempt("worker-b", "tenant-a", created.id(),
                now.plusSeconds(40), now.plusSeconds(70), 3).orElseThrow();
        var completed = second.attempt().complete("{\"sellerOrders\":[]}", now.plusSeconds(41));
        leases.saveUnderLease(completed, second.attempt().version(), second.leaseToken(), now.plusSeconds(42));

        var staleFailure = ordersCreated.fail("STALE", "old worker", now.plusSeconds(42));
        assertThrows(MarketplaceOptimisticLockException.class,
                () -> leases.saveUnderLease(staleFailure, ordersCreated.version(), first.leaseToken(), now.plusSeconds(4)));
    }

    @Test
    void failedCheckoutIsReopenedOnlyBySuccessfulLeaseClaim() throws Exception {
        JdbcCheckoutAttemptRepository attempts = new JdbcCheckoutAttemptRepository(dataSource);
        JdbcCheckoutAttemptLeaseRepository leases = new JdbcCheckoutAttemptLeaseRepository(dataSource);
        Instant now = Instant.now();
        var created = attempts.createOrLoad(checkoutAttempt(
                "tenant-a", "buyer-a", UUID.randomUUID(), "checkout-lease-retry", now));
        var failed = created.fail("TEMPORARY", "retry later", now.plusSeconds(1));
        attempts.save(failed, created.version());

        var retry = leases.claimAttempt("worker-a", "tenant-a", created.id(),
                now.plusSeconds(2), now.plusSeconds(32), 2).orElseThrow();
        assertEquals("STARTED", retry.attempt().status().name());
        assertEquals(failed.version() + 1, retry.attempt().version());
        assertEquals(1, retry.attemptNumber());
        assertTrue(leases.release(created.id(), "tenant-a", retry.leaseToken()));
    }



    @Test
    void heartbeatRenewalKeepsLeaseExclusiveUntilTheExtendedDeadline() throws Exception {
        JdbcCheckoutAttemptRepository attempts = new JdbcCheckoutAttemptRepository(dataSource);
        JdbcCheckoutAttemptLeaseRepository leases = new JdbcCheckoutAttemptLeaseRepository(dataSource);
        Instant now = Instant.now();
        var created = attempts.createOrLoad(checkoutAttempt(
                "tenant-a", "buyer-a", UUID.randomUUID(), "checkout-heartbeat", now));

        Instant firstExpiry = now.plusSeconds(10);
        var first = leases.claimAttempt("worker-a", "tenant-a", created.id(),
                now, firstExpiry, 3).orElseThrow();
        assertTrue(leases.renew(created.id(), "tenant-a", first.leaseToken(),
                now.plusSeconds(5), now.plusSeconds(20)));
        assertFalse(leases.renew(created.id(), "tenant-a", UUID.randomUUID(),
                now.plusSeconds(6), now.plusSeconds(30)));
        assertTrue(leases.claimAttempt("worker-b", "tenant-a", created.id(),
                now.plusSeconds(11), now.plusSeconds(31), 3).isEmpty());

        var reclaimed = leases.claimAttempt("worker-b", "tenant-a", created.id(),
                now.plusSeconds(21), now.plusSeconds(51), 3).orElseThrow();
        assertNotEquals(first.leaseToken(), reclaimed.leaseToken());
        assertEquals(2, reclaimed.attemptNumber());
    }

    @Test
    void expiredWorkerCannotPersistProgressBeforeOrAfterLeaseReclaim() throws Exception {
        JdbcCheckoutAttemptRepository attempts = new JdbcCheckoutAttemptRepository(dataSource);
        JdbcCheckoutAttemptLeaseRepository leases = new JdbcCheckoutAttemptLeaseRepository(dataSource);
        Instant now = Instant.now();
        var created = attempts.createOrLoad(checkoutAttempt(
                "tenant-a", "buyer-a", UUID.randomUUID(), "checkout-expired-worker", now));
        var first = leases.claimAttempt("worker-a", "tenant-a", created.id(),
                now, now.plusSeconds(10), 3).orElseThrow();
        var staleProgress = first.attempt().ordersCreated(now.plusSeconds(1));

        assertThrows(MarketplaceOptimisticLockException.class,
                () -> leases.saveUnderLease(staleProgress, first.attempt().version(),
                        first.leaseToken(), now.plusSeconds(11)));

        var second = leases.claimAttempt("worker-b", "tenant-a", created.id(),
                now.plusSeconds(11), now.plusSeconds(31), 3).orElseThrow();
        assertNotEquals(first.leaseToken(), second.leaseToken());
        assertFalse(leases.release(created.id(), "tenant-a", first.leaseToken()),
                "a stale worker must not release the reclaimed worker's lease");
        assertThrows(MarketplaceOptimisticLockException.class,
                () -> leases.saveUnderLease(staleProgress, first.attempt().version(),
                        first.leaseToken(), now.plusSeconds(12)));
        assertTrue(leases.release(created.id(), "tenant-a", second.leaseToken()));
    }


    @Test
    void concurrentSynchronousClaimsAllowExactlyOneWorker() throws Exception {
        JdbcCheckoutAttemptRepository attempts = new JdbcCheckoutAttemptRepository(dataSource);
        JdbcCheckoutAttemptLeaseRepository leases = new JdbcCheckoutAttemptLeaseRepository(dataSource);
        Instant now = Instant.now();
        var created = attempts.createOrLoad(checkoutAttempt(
                "tenant-a", "buyer-a", UUID.randomUUID(), "checkout-concurrent-claim", now));

        ExecutorService workers = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Callable<Optional<CheckoutAttemptLeaseRepository.Claim>> claim = () -> {
                ready.countDown();
                assertTrue(start.await(5, TimeUnit.SECONDS));
                return leases.claimAttempt(Thread.currentThread().getName(), "tenant-a", created.id(),
                        now.plusSeconds(1), now.plusSeconds(31), 3);
            };
            Future<Optional<CheckoutAttemptLeaseRepository.Claim>> first = workers.submit(claim);
            Future<Optional<CheckoutAttemptLeaseRepository.Claim>> second = workers.submit(claim);
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();

            var a = first.get(10, TimeUnit.SECONDS);
            var b = second.get(10, TimeUnit.SECONDS);
            assertEquals(1, (a.isPresent() ? 1 : 0) + (b.isPresent() ? 1 : 0));
            var winner = a.orElseGet(b::orElseThrow);
            assertTrue(leases.release(created.id(), "tenant-a", winner.leaseToken()));
        } finally {
            workers.shutdownNow();
        }
    }

    @Test
    void concurrentRecoveryWorkersClaimDistinctAttemptsWithoutOverlap() throws Exception {
        JdbcCheckoutAttemptRepository attempts = new JdbcCheckoutAttemptRepository(dataSource);
        JdbcCheckoutAttemptLeaseRepository leases = new JdbcCheckoutAttemptLeaseRepository(dataSource);
        Instant now = Instant.now();
        attempts.createOrLoad(checkoutAttempt("tenant-a", "buyer-a", UUID.randomUUID(),
                "checkout-recovery-a", now));
        attempts.createOrLoad(checkoutAttempt("tenant-a", "buyer-a", UUID.randomUUID(),
                "checkout-recovery-b", now.plusMillis(1)));

        ExecutorService workers = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Callable<Optional<CheckoutAttemptLeaseRepository.Claim>> claim = () -> {
                ready.countDown();
                assertTrue(start.await(5, TimeUnit.SECONDS));
                return leases.claimNext(Thread.currentThread().getName(),
                        now.plusSeconds(1), now.plusSeconds(31), 3);
            };
            Future<Optional<CheckoutAttemptLeaseRepository.Claim>> first = workers.submit(claim);
            Future<Optional<CheckoutAttemptLeaseRepository.Claim>> second = workers.submit(claim);
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();

            var a = first.get(10, TimeUnit.SECONDS).orElseThrow();
            var b = second.get(10, TimeUnit.SECONDS).orElseThrow();
            assertNotEquals(a.attempt().id(), b.attempt().id());
            assertNotEquals(a.leaseToken(), b.leaseToken());
            assertTrue(leases.release(a.attempt().id(), a.attempt().tenantId(), a.leaseToken()));
            assertTrue(leases.release(b.attempt().id(), b.attempt().tenantId(), b.leaseToken()));
        } finally {
            workers.shutdownNow();
        }
    }

    @Test
    void recoveryClaimHonorsAttemptLimitAndDoesNotClaimAfterExhaustion() throws Exception {
        JdbcCheckoutAttemptRepository attempts = new JdbcCheckoutAttemptRepository(dataSource);
        JdbcCheckoutAttemptLeaseRepository leases = new JdbcCheckoutAttemptLeaseRepository(dataSource);
        Instant now = Instant.now();
        var created = attempts.createOrLoad(checkoutAttempt(
                "tenant-a", "buyer-a", UUID.randomUUID(), "checkout-exhausted", now));

        var first = leases.claimAttempt("worker-a", "tenant-a", created.id(),
                now, now.plusSeconds(10), 2).orElseThrow();
        assertEquals(1, first.attemptNumber());
        assertTrue(leases.release(created.id(), "tenant-a", first.leaseToken()));

        var second = leases.claimAttempt("worker-b", "tenant-a", created.id(),
                now.plusSeconds(11), now.plusSeconds(21), 2).orElseThrow();
        assertEquals(2, second.attemptNumber());
        assertTrue(leases.release(created.id(), "tenant-a", second.leaseToken()));

        assertTrue(leases.claimAttempt("worker-c", "tenant-a", created.id(),
                now.plusSeconds(22), now.plusSeconds(32), 2).isEmpty());
        assertTrue(leases.claimNext("worker-c", now.plusSeconds(22),
                now.plusSeconds(32), 2).isEmpty());
    }

    @Test
    void subscriberInboxDeduplicatesByConsumerAndEventAndCommitsWithSideEffect() throws Exception {
        JdbcMarketplaceInboxStore inbox = new JdbcMarketplaceInboxStore();
        UUID eventId = UUID.randomUUID();
        Instant occurredAt = Instant.now();

        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            assertTrue(inbox.processOnce(c, "discovery-v1", eventId, "tenant-a",
                    "marketplace.listing.published.v1", occurredAt));
            try (PreparedStatement sideEffect = c.prepareStatement(
                    "INSERT INTO marketplace_inbox (consumer_name,event_id,tenant_id,event_type,occurred_at,processed_at) VALUES ('side-effect',?,'tenant-a','test',?,CURRENT_TIMESTAMP)")) {
                sideEffect.setObject(1, UUID.randomUUID());
                sideEffect.setTimestamp(2, Timestamp.from(occurredAt));
                sideEffect.executeUpdate();
            }
            c.commit();
        }

        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            assertFalse(inbox.processOnce(c, "discovery-v1", eventId, "tenant-a",
                    "marketplace.listing.published.v1", occurredAt),
                    "same consumer/event pair must be a no-op on redelivery");
            assertTrue(inbox.processOnce(c, "another-consumer-v1", eventId, "tenant-a",
                    "marketplace.listing.published.v1", occurredAt),
                    "each subscriber has an independent delivery receipt");
            c.commit();
        }
    }

    @Test
    void inboxReceiptRollsBackWhenProjectionSideEffectFails() throws Exception {
        JdbcMarketplaceInboxStore inbox = new JdbcMarketplaceInboxStore();
        UUID eventId = UUID.randomUUID();
        Instant occurredAt = Instant.now();

        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            assertTrue(inbox.processOnce(c, "discovery-v1", eventId, "tenant-a",
                    "marketplace.listing.published.v1", occurredAt));
            c.rollback();
        }
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            assertTrue(inbox.processOnce(c, "discovery-v1", eventId, "tenant-a",
                    "marketplace.listing.published.v1", occurredAt),
                    "a rolled-back receipt must not suppress a legitimate retry");
            c.commit();
        }
    }

    private tech.kayys.numou.commerce.marketplace.domain.CheckoutAttempt checkoutAttempt(
            String tenant, String buyer, UUID cartId, String key, Instant now) {
        return new tech.kayys.numou.commerce.marketplace.domain.CheckoutAttempt(
                UUID.randomUUID(), tenant, buyer, cartId, key,
                "{\"cartId\":\"" + cartId + "\"}",
                tech.kayys.numou.commerce.marketplace.domain.CheckoutAttemptStatus.STARTED,
                0, null, null, null, now, now);
    }

    private MarketplaceOutboxEvent event(String tenant, String aggregateType, String aggregateId, String type) {
        return new MarketplaceOutboxEvent(UUID.randomUUID(), tenant, aggregateType, aggregateId,
                type, "{\"schemaVersion\":1}", Instant.now());
    }

    private JdbcMarketplaceOutboxStore.ClaimedEvent claimed(String tenant, UUID aggregateId, String type) {
        return new JdbcMarketplaceOutboxStore.ClaimedEvent(UUID.randomUUID(), tenant,
                type.contains("storefront") ? "marketplace-storefront" : "marketplace-listing",
                aggregateId.toString(), type, "{}", Instant.now(), UUID.randomUUID(), 0);
    }

    private UUID seedStorefront(String tenant, String seller, String status) throws SQLException {
        UUID id = UUID.randomUUID();
        Instant at = Instant.parse("2026-01-01T00:00:00Z");
        try (Connection c = dataSource.getConnection(); PreparedStatement s = c.prepareStatement("""
                INSERT INTO marketplace_storefront
                (id,tenant_id,seller_party_id,slug,display_name,description,status,created_at,updated_at)
                VALUES (?,?,?,?,?,?,?, ?,?)
                """)) {
            s.setObject(1,id); s.setString(2,tenant); s.setString(3,seller); s.setString(4,"store-"+seller);
            s.setString(5,"Seller Store"); s.setString(6,""); s.setString(7,status);
            s.setTimestamp(8,Timestamp.from(at)); s.setTimestamp(9,Timestamp.from(at)); s.executeUpdate();
        }
        return id;
    }

    private UUID seedListing(String tenant, String seller, String status) throws SQLException {
        UUID id = UUID.randomUUID();
        Instant at = Instant.parse("2026-01-01T00:00:00Z");
        try (Connection c = dataSource.getConnection(); PreparedStatement s = c.prepareStatement("""
                INSERT INTO marketplace_listing
                (id,tenant_id,seller_party_id,offering_id,price_book_id,title,description,status,created_at,updated_at)
                VALUES (?,?,?,?,?,?,?,?,?,?)
                """)) {
            s.setObject(1,id); s.setString(2,tenant); s.setString(3,seller); s.setString(4,"offering-1");
            s.setString(5,"price-book-1"); s.setString(6,"Listing"); s.setString(7,"Description");
            s.setString(8,status); s.setTimestamp(9,Timestamp.from(at)); s.setTimestamp(10,Timestamp.from(at));
            s.executeUpdate();
        }
        return id;
    }

    private void updateListing(Connection c, UUID id, String tenant, Instant expected,
                               String status, Instant updatedAt) throws SQLException {
        try (PreparedStatement s = c.prepareStatement("""
                UPDATE marketplace_listing SET status=?, updated_at=?
                WHERE tenant_id=? AND id=? AND updated_at=?
                """)) {
            s.setString(1,status); s.setTimestamp(2,Timestamp.from(updatedAt)); s.setString(3,tenant);
            s.setObject(4,id); s.setTimestamp(5,Timestamp.from(expected));
            assertEquals(1,s.executeUpdate());
        }
    }

    private String listingStatus(UUID id) throws SQLException {
        try (Connection c=dataSource.getConnection(); PreparedStatement s=c.prepareStatement(
                "SELECT status FROM marketplace_listing WHERE id=?")) {
            s.setObject(1,id); try(ResultSet r=s.executeQuery()){assertTrue(r.next());return r.getString(1);}
        }
    }

    private int outboxCount() throws SQLException {
        try(Connection c=dataSource.getConnection();Statement s=c.createStatement();
            ResultSet r=s.executeQuery("SELECT count(*) FROM marketplace_outbox")){r.next();return r.getInt(1);}
    }

    private int projectionCount(String tenant, UUID id) throws SQLException {
        try(Connection c=dataSource.getConnection();PreparedStatement s=c.prepareStatement(
                "SELECT count(*) FROM marketplace_listing_search WHERE tenant_id=? AND listing_id=?")){
            s.setString(1,tenant);s.setObject(2,id);try(ResultSet r=s.executeQuery()){r.next();return r.getInt(1);}
        }
    }
}
