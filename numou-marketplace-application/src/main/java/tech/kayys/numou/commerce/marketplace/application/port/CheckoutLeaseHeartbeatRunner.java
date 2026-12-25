package tech.kayys.numou.commerce.marketplace.application.port;

import java.time.Duration;
import java.util.concurrent.Callable;
import java.util.function.BooleanSupplier;

/**
 * Host-supplied scheduler that runs periodic lease heartbeats while an operation is active.
 * It must stop the operation and fail when a heartbeat returns false or throws.
 */
public interface CheckoutLeaseHeartbeatRunner {
    <T> T execute(Callable<T> operation, BooleanSupplier heartbeat, Duration interval);
}
