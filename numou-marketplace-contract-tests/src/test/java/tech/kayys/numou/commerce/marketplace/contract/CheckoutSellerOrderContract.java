package tech.kayys.numou.commerce.marketplace.contract;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tech.kayys.numou.commerce.marketplace.application.port.CheckoutExecutionResult;
import tech.kayys.numou.commerce.marketplace.application.port.CheckoutSellerOrderPort;
import tech.kayys.numou.commerce.marketplace.domain.MarketplaceOrderLine;

/**
 * Extend this contract in each host Order adapter test suite.
 * Order remains authoritative; Marketplace only supplies stable identity and snapshots.
 */
public abstract class CheckoutSellerOrderContract {
    protected abstract CheckoutSellerOrderPort sellerOrders();

    protected CheckoutSellerOrderPort.SellerOrderCommand sellerOrderCommand(
            String tenantId, String idempotencyKey, int quantity) {
        return new CheckoutSellerOrderPort.SellerOrderCommand(
                tenantId, "buyer-contract",
                UUID.fromString("10000000-0000-0000-0000-000000000001"),
                UUID.fromString("20000000-0000-0000-0000-000000000001"),
                "seller-contract", idempotencyKey, "reservation-contract", "pricing-quote-contract",
                "IDR", List.of(new MarketplaceOrderLine("listing-contract", "product-contract",
                        "offering-contract", "seller-contract", "Contract item",
                        BigDecimal.valueOf(quantity), "EA", new BigDecimal("1250.00"), "IDR")));
    }

    @Test
    void repeatedIdenticalCommandReturnsTheOriginalSellerOrder() {
        var port = sellerOrders();
        var command = sellerOrderCommand("tenant-contract", "seller-order-contract-key", 2);

        CheckoutExecutionResult.SellerOrderReference first = port.createOrGet(command);
        CheckoutExecutionResult.SellerOrderReference replay = port.createOrGet(command);

        assertNotNull(first);
        assertNotNull(replay);
        assertEquals(first.orderId(), replay.orderId());
        assertEquals(first.sellerPartyId(), replay.sellerPartyId());
        assertEquals(first.externalOrderReference(), replay.externalOrderReference());
    }

    @Test
    void reusingKeyWithChangedCommandIsRejected() {
        var port = sellerOrders();
        port.createOrGet(sellerOrderCommand("tenant-contract", "seller-order-conflict-key", 2));

        assertThrows(RuntimeException.class, () -> port.createOrGet(
                sellerOrderCommand("tenant-contract", "seller-order-conflict-key", 3)),
                "same tenant/key with a different immutable order payload must conflict");
    }
}
