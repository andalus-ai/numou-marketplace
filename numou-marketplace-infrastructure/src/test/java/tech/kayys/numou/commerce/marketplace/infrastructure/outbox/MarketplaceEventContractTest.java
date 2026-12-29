package tech.kayys.numou.commerce.marketplace.infrastructure.outbox;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class MarketplaceEventContractTest {
    @Test
    void acceptsKnownVersionOneEventTypes() {
        assertEquals(1, MarketplaceEventContract.requireSupportedVersion("marketplace.listing.published.v1"));
        assertEquals(1, MarketplaceEventContract.requireSupportedVersion("marketplace.storefront.activated.v1"));
        assertEquals(1, MarketplaceEventContract.requireSupportedVersion("marketplace.checkout-attempt.started.v1"));
        assertEquals(1, MarketplaceEventContract.requireSupportedVersion("marketplace.checkout-attempt.retried.v1"));
        assertEquals(1, MarketplaceEventContract.requireSupportedVersion("marketplace.checkout-attempt.orders-created.v1"));
        assertEquals(1, MarketplaceEventContract.requireSupportedVersion("marketplace.checkout-attempt.completed.v1"));
        assertEquals(1, MarketplaceEventContract.requireSupportedVersion("marketplace.checkout-attempt.failed.v1"));
        assertEquals(1, MarketplaceEventContract.requireSupportedVersion("marketplace.checkout-seller-progress.quoted.v1"));
        assertEquals(1, MarketplaceEventContract.requireSupportedVersion("marketplace.checkout-seller-progress.reserved.v1"));
        assertEquals(1, MarketplaceEventContract.requireSupportedVersion("marketplace.checkout-seller-progress.order-created.v1"));
    }

    @Test
    void rejectsUnknownEventAndUnsupportedFutureVersion() {
        assertThrows(UnsupportedMarketplaceEventVersionException.class,
                () -> MarketplaceEventContract.requireSupportedVersion("marketplace.listing.published.v2"));
        assertThrows(UnsupportedMarketplaceEventVersionException.class,
                () -> MarketplaceEventContract.requireSupportedVersion("marketplace.order.created.v1"));
    }

    @Test
    void validatesEnvelopeAndAllowsAdditiveUnknownPayloadFields() {
        MarketplaceOutboxEvent event = new MarketplaceOutboxEvent(UUID.randomUUID(), "tenant-a",
                "marketplace-listing", UUID.randomUUID().toString(),
                "marketplace.listing.published.v1",
                "{\"listingId\":\"123\",\"newOptionalField\":true}",
                Instant.parse("2026-12-26T00:00:00Z"));
        assertDoesNotThrow(() -> MarketplaceEventContract.validateEnvelope(event));
    }

    @Test
    void rejectsMalformedVersionSuffix() {
        assertThrows(IllegalArgumentException.class,
                () -> MarketplaceEventContract.requireSupportedVersion("marketplace.listing.published"));
    }
}
