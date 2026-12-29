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
        MarketplaceCart cart = carts.getCart(cartId);
        CheckoutPlan plan = switch (cart.status()) {
            case ACTIVE -> carts.beginCheckout(cartId, key);
            case CHECKOUT_PENDING -> carts.resumeCheckout(cartId, key);
            case CHECKED_OUT -> carts.replayCheckoutPlan(cartId, key);
            case ABANDONED -> throw new IllegalStateException("abandoned carts cannot be checked out");
        };

        CheckoutExecutionResult result = Objects.requireNonNull(
                attempts.checkout(plan, key), "checkout attempt returned no result");
        // The attempt service validates the full seller-order set before returning success.
        // This transition is idempotent so a retry can repair a lost cart-completion response.
        carts.completeCheckout(cartId);
        return result;
    }

    private static String requiredKey(String value) {
        if (value == null || value.isBlank() || value.length() > 200)
            throw new IllegalArgumentException("idempotencyKey must contain 1 to 200 characters");
        return value.trim();
    }
}
