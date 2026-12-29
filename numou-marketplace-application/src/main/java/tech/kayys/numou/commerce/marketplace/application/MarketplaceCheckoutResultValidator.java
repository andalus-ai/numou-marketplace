package tech.kayys.numou.commerce.marketplace.application;

import tech.kayys.numou.commerce.marketplace.application.port.CheckoutExecutionResult;
import tech.kayys.numou.commerce.marketplace.domain.CheckoutPlan;

import java.util.HashSet;
import java.util.Objects;
import java.util.Set;

/** Shared guard preventing any cart from becoming CHECKED_OUT on a partial/foreign order set. */
public final class MarketplaceCheckoutResultValidator {
    private MarketplaceCheckoutResultValidator() { }

    public static void validate(CheckoutPlan plan, CheckoutExecutionResult result) {
        Objects.requireNonNull(plan, "plan is required");
        Objects.requireNonNull(result, "checkout execution result");
        if (result.sellerOrders().size() != plan.sellerOrders().size())
            throw new IllegalStateException("checkout execution returned an incomplete seller order set");
        Set<String> expected = new HashSet<>();
        plan.sellerOrders().forEach(order -> expected.add(order.sellerPartyId() + ":" + order.orderId()));
        Set<String> actual = new HashSet<>();
        result.sellerOrders().forEach(order -> actual.add(order.sellerPartyId() + ":" + order.orderId()));
        if (actual.size() != result.sellerOrders().size() || !actual.equals(expected))
            throw new IllegalStateException("checkout execution returned missing, duplicate, or unexpected seller orders");
    }
}
