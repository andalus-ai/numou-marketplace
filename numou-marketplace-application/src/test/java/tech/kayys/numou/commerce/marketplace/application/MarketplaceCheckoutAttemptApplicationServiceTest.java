package tech.kayys.numou.commerce.marketplace.application;

import org.junit.jupiter.api.Test;
import tech.kayys.numou.commerce.marketplace.application.port.*;
import tech.kayys.numou.commerce.marketplace.domain.*;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class MarketplaceCheckoutAttemptApplicationServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-26T03:00:00Z");

    @Test
    void retryExecutesThePersistedPlanInsteadOfARebuiltMutableCartPlan() {
        Fixture f = new Fixture();
        CheckoutPlan accepted = plan(f.cartId, "seller-original");
        CheckoutPlan rebuilt = plan(f.cartId, "seller-changed");
        f.codec.plans.put("{\"plan\":\"accepted\"}", accepted);
        f.codec.plans.put("{\"plan\":\"rebuilt\"}", rebuilt);
        f.repository.put(attempt(f.cartId, "checkout-key", "{\"plan\":\"accepted\"}",
                CheckoutAttemptStatus.STARTED, null));

        CheckoutExecutionResult result = f.service.checkout(rebuilt, "checkout-key");

        assertEquals(1, f.execution.calls);
        assertEquals(accepted.sellerOrders().getFirst().orderId(), f.execution.lastPlan.sellerOrders().getFirst().orderId());
        assertEquals("seller-original", f.execution.lastPlan.sellerOrders().getFirst().sellerPartyId());
        assertEquals(CheckoutAttemptStatus.COMPLETED,
                f.repository.current.status());
        assertEquals("order-original", result.sellerOrders().getFirst().externalOrderReference());
        assertEquals(0, f.codec.encodePlanCalls, "existing idempotency keys must not re-encode mutable cart state");
    }

    @Test
    void completedAttemptReplaysStoredResultWithoutClaimingOrExecutingAgain() {
        Fixture f = new Fixture();
        CheckoutPlan rebuilt = plan(f.cartId, "seller-changed");
        f.codec.plans.put("{\"plan\":\"accepted\"}", plan(f.cartId, "seller-original"));
        CheckoutExecutionResult stored = result("seller-original", UUID.randomUUID(), "order-original");
        f.codec.results.put("{\"result\":\"accepted\"}", stored);
        f.repository.put(attempt(f.cartId, "checkout-key", "{\"plan\":\"accepted\"}",
                CheckoutAttemptStatus.COMPLETED, "{\"result\":\"accepted\"}"));

        CheckoutExecutionResult replay = f.service.checkout(rebuilt, "checkout-key");

        assertEquals(stored, replay);
        assertEquals(0, f.execution.calls);
        assertEquals(0, f.leases.claimCalls);
        assertEquals(0, f.codec.encodePlanCalls);
    }

    private static CheckoutAttempt attempt(UUID cartId, String key, String planJson,
            CheckoutAttemptStatus status, String resultJson) {
        return new CheckoutAttempt(UUID.randomUUID(), "tenant-a", "buyer-a", cartId, key,
                planJson, status, 0, resultJson, null, null, NOW.minusSeconds(10), NOW.minusSeconds(10));
    }

    private static CheckoutPlan plan(UUID cartId, String seller) {
        MarketplaceCartLine line = new MarketplaceCartLine(UUID.randomUUID(),
                "offering-" + seller, seller, "quote-" + seller, 1);
        return new CheckoutPlan(cartId, "tenant-a", "buyer-a",
                List.of(new SellerOrderDraft(UUID.nameUUIDFromBytes(seller.getBytes()), seller, List.of(line))));
    }

    private static CheckoutExecutionResult result(String seller, UUID orderId, String reference) {
        return new CheckoutExecutionResult(List.of(
                new CheckoutExecutionResult.SellerOrderReference(orderId, seller, reference)));
    }

    private static final class Fixture {
        final UUID cartId = UUID.randomUUID();
        final InMemoryAttempts repository = new InMemoryAttempts();
        final InMemoryLeases leases = new InMemoryLeases(repository);
        final FakeCodec codec = new FakeCodec();
        final RecordingExecution execution = new RecordingExecution();
        final MarketplaceCheckoutAttemptApplicationService service =
                new MarketplaceCheckoutAttemptApplicationService(repository, leases,
                        () -> "tenant-a", () -> "buyer-a", execution, codec,
                        new DirectHeartbeatRunner(), Clock.fixed(NOW, ZoneOffset.UTC),
                        "sync-worker", Duration.ofSeconds(30), Duration.ofSeconds(5), 3);
    }

    private static final class InMemoryAttempts implements CheckoutAttemptRepository {
        CheckoutAttempt current;
        void put(CheckoutAttempt attempt) { current = attempt; }
        @Override public CheckoutAttempt createOrLoad(CheckoutAttempt attempt) {
            if (current == null) current = attempt;
            return current;
        }
        @Override public Optional<CheckoutAttempt> findByTenantAndIdempotencyKey(
                String tenant, String buyer, String key) {
            if (current == null || !current.tenantId().equals(tenant)
                    || !current.buyerPartyId().equals(buyer) || !current.idempotencyKey().equals(key))
                return Optional.empty();
            return Optional.of(current);
        }
        @Override public CheckoutAttempt save(CheckoutAttempt attempt, long expectedVersion) {
            if (current == null || current.version() != expectedVersion)
                throw new IllegalStateException("stale version");
            current = attempt;
            return attempt;
        }
    }

    private static final class InMemoryLeases implements CheckoutAttemptLeaseRepository {
        final InMemoryAttempts attempts;
        int claimCalls;
        InMemoryLeases(InMemoryAttempts attempts) { this.attempts = attempts; }
        @Override public Optional<Claim> claimNext(String worker, Instant now, Instant until, int max) {
            return Optional.empty();
        }
        @Override public Optional<Claim> claimAttempt(String worker, String tenant, UUID id,
                Instant now, Instant until, int max) {
            claimCalls++;
            CheckoutAttempt attempt = attempts.current;
            if (attempt == null || !attempt.id().equals(id) || !attempt.tenantId().equals(tenant))
                return Optional.empty();
            if (attempt.status() == CheckoutAttemptStatus.FAILED) {
                CheckoutAttempt retried = attempt.retry(now);
                attempts.save(retried, attempt.version());
                attempt = retried;
            }
            return Optional.of(new Claim(attempt, worker, UUID.randomUUID(), until, 1));
        }
        @Override public boolean renew(UUID id, String tenant, UUID token, Instant now, Instant until) {
            return true;
        }
        @Override public CheckoutAttempt saveUnderLease(CheckoutAttempt attempt, long expected,
                UUID token, Instant now) {
            return attempts.save(attempt, expected);
        }
        @Override public boolean release(UUID id, String tenant, UUID token) { return true; }
    }

    private static final class DirectHeartbeatRunner implements CheckoutLeaseHeartbeatRunner {
        @Override public <T> T execute(java.util.concurrent.Callable<T> operation,
                java.util.function.BooleanSupplier heartbeat, Duration interval) {
            try {
                if (!heartbeat.getAsBoolean()) throw new IllegalStateException("lease lost");
                return operation.call();
            } catch (RuntimeException e) {
                throw e;
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }
    }

    private static final class RecordingExecution implements CheckoutExecutionPort {
        int calls;
        CheckoutPlan lastPlan;
        @Override public CheckoutExecutionResult execute(String tenant, String buyer, CheckoutPlan plan) {
            throw new AssertionError("attempt-aware overload must be used");
        }
        @Override public CheckoutExecutionResult execute(String tenant, String buyer,
                CheckoutPlan plan, UUID attemptId) {
            calls++;
            lastPlan = plan;
            SellerOrderDraft order = plan.sellerOrders().getFirst();
            return result(order.sellerPartyId(), order.orderId(), "order-original");
        }
    }

    private static final class FakeCodec implements CheckoutSnapshotCodec {
        final Map<String, CheckoutPlan> plans = new HashMap<>();
        final Map<String, CheckoutExecutionResult> results = new HashMap<>();
        int encodePlanCalls;
        @Override public String encodePlan(CheckoutPlan plan) {
            encodePlanCalls++;
            return "{\"plan\":\"rebuilt\"}";
        }
        @Override public CheckoutPlan decodePlan(String json) {
            CheckoutPlan plan = plans.get(json);
            if (plan == null) throw new IllegalArgumentException("unknown plan snapshot " + json);
            return plan;
        }
        @Override public String encodeResult(CheckoutExecutionResult result) {
            return "{\"result\":\"executed\"}";
        }
        @Override public CheckoutExecutionResult decodeResult(String json) {
            CheckoutExecutionResult result = results.get(json);
            if (result == null) throw new IllegalArgumentException("unknown result snapshot " + json);
            return result;
        }
    }
}
