package tech.kayys.numou.commerce.marketplace.infrastructure.outbox;

import tech.kayys.numou.commerce.marketplace.domain.CheckoutSellerProgress;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

/** Stable, versioned outbox events for each seller partition checkpoint. */
public final class CheckoutSellerProgressOutboxEventFactory {
    private static final String AGGREGATE_TYPE = "marketplace-checkout-seller-progress";

    private CheckoutSellerProgressOutboxEventFactory() { }

    public static MarketplaceOutboxEvent quoted(CheckoutSellerProgress progress) {
        return event(progress, "marketplace.checkout-seller-progress.quoted.v1");
    }

    public static MarketplaceOutboxEvent changed(CheckoutSellerProgress progress) {
        String type = switch (progress.status()) {
            case QUOTED -> "marketplace.checkout-seller-progress.quoted.v1";
            case RESERVED -> "marketplace.checkout-seller-progress.reserved.v1";
            case ORDER_CREATED -> "marketplace.checkout-seller-progress.order-created.v1";
        };
        return event(progress, type);
    }

    private static MarketplaceOutboxEvent event(CheckoutSellerProgress progress, String type) {
        String payload = """
                {"schemaVersion":1,"checkoutAttemptId":"%s","cartId":"%s",
                 "sellerOrderId":"%s","sellerPartyId":"%s","pricingQuoteId":"%s",
                 "inventoryReservationId":%s,"status":"%s","version":%d}
                """.formatted(progress.checkoutAttemptId(), progress.cartId(), progress.sellerOrderId(),
                json(progress.sellerPartyId()), json(progress.pricingQuoteId()),
                progress.inventoryReservationId() == null ? "null"
                        : "\"" + json(progress.inventoryReservationId()) + "\"",
                progress.status().name(), progress.version()).trim();
        UUID eventId = UUID.nameUUIDFromBytes(
                (progress.id() + ":" + progress.version() + ":" + type).getBytes(StandardCharsets.UTF_8));
        return new MarketplaceOutboxEvent(eventId, progress.tenantId(), AGGREGATE_TYPE,
                progress.id().toString(), type, payload, progress.updatedAt());
    }

    private static String json(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t");
    }
}
