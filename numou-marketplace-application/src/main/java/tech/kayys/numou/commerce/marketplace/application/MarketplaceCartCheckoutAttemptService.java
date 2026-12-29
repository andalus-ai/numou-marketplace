package tech.kayys.numou.commerce.marketplace.application;

import tech.kayys.numou.commerce.marketplace.application.port.CheckoutExecutionResult;
import tech.kayys.numou.commerce.marketplace.application.port.MarketplaceCheckoutAttemptPort;
import tech.kayys.numou.commerce.marketplace.domain.CheckoutPlan;
import tech.kayys.numou.commerce.marketplace.domain.MarketplaceCart;
import tech.kayys.numou.commerce.marketplace.domain.MarketplaceCartStatus;

import java.util.Objects;
import java.util.UUID;

/**
 * Coordinates the durable cart state and checkout-attempt state machines.
 * A cart is completed only after the attempt port returns its validated complete result.
 */
public final class MarketplaceCartCheckoutAttemptService {
    private final MarketplaceCartApplicationService carts;
    private final MarketplaceCheckoutAttemptPort attempts;

    public MarketplaceCartCheckoutAttemptService(MarketplaceCartApplicationService carts,
            MarketplaceCheckoutAttemptPort attempts) {
        this.carts = Objects.requireNonNull(carts);
        this.attempts = Objects.requireNonNull(attempts);
    }

    public CheckoutExecutionResult checkout(UUID cartId, String idempotencyKey) {
        Objects.requireNonNull(cartId, "cartId is required");
        String key = requiredKey(idempotencyKey);
        CheckoutPlan plan = resolvePlan(cartId, key);

        CheckoutExecutionResult result = Objects.requireNonNull(
                attempts.checkout(plan, key), "checkout attempt returned no result");
        MarketplaceCheckoutResultValidator.validate(plan, result);
        // The attempt service validates the full seller-order set before returning success.
        // This transition is idempotent so a retry can repair a lost cart-completion response.
        carts.completeCheckout(cartId);
        return result;
    }

    private CheckoutPlan resolvePlan(UUID cartId, String key) {
        MarketplaceCart cart = carts.getCart(cartId);
        return switch (cart.status()) {
            case ACTIVE -> beginOrRecoverRace(cartId, key);
            case CHECKOUT_PENDING -> carts.resumeCheckout(cartId, key);
            case CHECKED_OUT -> carts.replayCheckoutPlan(cartId, key);
            case ABANDONED -> throw new IllegalStateException("abandoned carts cannot be checked out");
        };
    }

    private CheckoutPlan beginOrRecoverRace(UUID cartId, String key) {
        try {
            return carts.beginCheckout(cartId, key);
        } catch (RuntimeException beginFailure) {
            try {
                MarketplaceCart latest = carts.getCart(cartId);
                if (latest.status() == MarketplaceCartStatus.CHECKOUT_PENDING)
                    return carts.resumeCheckout(cartId, key);
                if (latest.status() == MarketplaceCartStatus.CHECKED_OUT)
                    return carts.replayCheckoutPlan(cartId, key);
            } catch (RuntimeException recoveryFailure) {
                beginFailure.addSuppressed(recoveryFailure);
            }
            throw beginFailure;
        }
    }

    private static String requiredKey(String value) {
        if (value == null || value.isBlank() || value.length() > 200)
            throw new IllegalArgumentException("idempotencyKey must contain 1 to 200 characters");
        return value.trim();
    }
}
