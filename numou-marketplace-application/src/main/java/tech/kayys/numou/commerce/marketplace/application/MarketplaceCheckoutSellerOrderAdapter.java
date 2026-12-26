package tech.kayys.numou.commerce.marketplace.application;

import tech.kayys.numou.commerce.marketplace.application.port.CheckoutExecutionResult;
import tech.kayys.numou.commerce.marketplace.application.port.CheckoutSellerOrderPort;
import tech.kayys.numou.commerce.marketplace.domain.MarketplaceOrder;

import java.util.Objects;

/**
 * In-process checkout adapter: Marketplace remains the authoritative seller-order owner.
 * The application service validates command scope against authenticated tenant/actor context.
 */
public final class MarketplaceCheckoutSellerOrderAdapter implements CheckoutSellerOrderPort {
    private final MarketplaceOrderApplicationService orders;

    public MarketplaceCheckoutSellerOrderAdapter(MarketplaceOrderApplicationService orders) {
        this.orders = Objects.requireNonNull(orders, "orders is required");
    }

    @Override
    public CheckoutExecutionResult.SellerOrderReference createOrGet(SellerOrderCommand command) {
        Objects.requireNonNull(command, "command is required");
        MarketplaceOrder order = orders.createForCheckout(
                command.tenantId(),
                command.buyerPartyId(),
                command.sellerOrderId(),
                command.idempotencyKey(),
                command.lines(),
                command.currency(),
                command.pricingQuoteId(),
                command.inventoryReservationId());
        if (!command.sellerPartyId().equals(order.lines().get(0).sellerId())) {
            throw new IllegalStateException("Persisted seller order does not match the requested seller");
        }
        return new CheckoutExecutionResult.SellerOrderReference(
                order.id(), command.sellerPartyId(), order.id().toString());
    }
}
