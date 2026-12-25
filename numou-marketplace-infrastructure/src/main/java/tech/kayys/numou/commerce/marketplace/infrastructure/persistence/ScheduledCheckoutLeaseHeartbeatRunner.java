package tech.kayys.numou.commerce.marketplace.infrastructure.persistence;

import tech.kayys.numou.commerce.marketplace.application.MarketplaceCheckoutLeaseLostException;
import tech.kayys.numou.commerce.marketplace.application.port.CheckoutLeaseHeartbeatRunner;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

/**
 * Scheduler-backed heartbeat runner. The executor lifecycle belongs to the host runtime;
 * this adapter only schedules and cancels one periodic task per active checkout.
 */
public final class ScheduledCheckoutLeaseHeartbeatRunner implements CheckoutLeaseHeartbeatRunner {
    private final ScheduledExecutorService scheduler;

    public ScheduledCheckoutLeaseHeartbeatRunner(ScheduledExecutorService scheduler) {
        this.scheduler = Objects.requireNonNull(scheduler);
    }

    @Override
    public <T> T execute(Callable<T> operation, BooleanSupplier heartbeat, Duration interval) {
        Objects.requireNonNull(operation, "operation");
        Objects.requireNonNull(heartbeat, "heartbeat");
        Objects.requireNonNull(interval, "interval");
        if (interval.isZero() || interval.isNegative())
            throw new IllegalArgumentException("heartbeat interval must be positive");

        Thread operationThread = Thread.currentThread();
        AtomicBoolean active = new AtomicBoolean(true);
        AtomicReference<MarketplaceCheckoutLeaseLostException> lost = new AtomicReference<>();
        long intervalMillis = Math.max(1, interval.toMillis());
        ScheduledFuture<?> future = scheduler.scheduleAtFixedRate(() -> {
            if (!active.get() || lost.get() != null) return;
            try {
                if (!heartbeat.getAsBoolean()) {
                    lost.compareAndSet(null, new MarketplaceCheckoutLeaseLostException(
                            "checkout lease renewal was rejected"));
                    operationThread.interrupt();
                }
            } catch (RuntimeException failure) {
                lost.compareAndSet(null, new MarketplaceCheckoutLeaseLostException(
                        "checkout lease heartbeat failed: " + failure.getClass().getSimpleName()));
                operationThread.interrupt();
            }
        }, intervalMillis, intervalMillis, TimeUnit.MILLISECONDS);

        try {
            T result = operation.call();
            MarketplaceCheckoutLeaseLostException failure = lost.get();
            if (failure != null) throw failure;
            return result;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            MarketplaceCheckoutLeaseLostException failure = lost.get();
            if (failure != null) throw failure;
            throw new IllegalStateException("checkout execution was interrupted", interrupted);
        } catch (RuntimeException failure) {
            MarketplaceCheckoutLeaseLostException leaseFailure = lost.get();
            if (leaseFailure != null) {
                leaseFailure.addSuppressed(failure);
                throw leaseFailure;
            }
            throw failure;
        } catch (Exception failure) {
            MarketplaceCheckoutLeaseLostException leaseFailure = lost.get();
            if (leaseFailure != null) {
                leaseFailure.addSuppressed(failure);
                throw leaseFailure;
            }
            throw new IllegalStateException("checkout execution failed", failure);
        } finally {
            active.set(false);
            future.cancel(false);
        }
    }
}
