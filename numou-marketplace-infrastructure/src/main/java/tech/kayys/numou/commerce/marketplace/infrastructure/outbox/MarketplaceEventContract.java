package tech.kayys.numou.commerce.marketplace.infrastructure.outbox;

import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Compatibility rules for Marketplace integration-event type identifiers. */
public final class MarketplaceEventContract {
    private static final Pattern VERSIONED_TYPE =
            Pattern.compile("^marketplace\\.[a-z0-9-]+\\.[a-z0-9-]+\\.v([1-9][0-9]*)$");
    private static final Map<String, Integer> SUPPORTED = Map.ofEntries(
            Map.entry("marketplace.listing.published", 1),
            Map.entry("marketplace.listing.paused", 1),
            Map.entry("marketplace.listing.archived", 1),
            Map.entry("marketplace.storefront.activated", 1),
            Map.entry("marketplace.storefront.suspended", 1),
            Map.entry("marketplace.storefront.archived", 1),
            Map.entry("marketplace.checkout-attempt.started", 1),
            Map.entry("marketplace.checkout-attempt.retried", 1),
            Map.entry("marketplace.checkout-attempt.orders-created", 1),
            Map.entry("marketplace.checkout-attempt.completed", 1),
            Map.entry("marketplace.checkout-attempt.failed", 1),
            Map.entry("marketplace.checkout-seller-progress.quoted", 1),
            Map.entry("marketplace.checkout-seller-progress.reserved", 1),
            Map.entry("marketplace.checkout-seller-progress.order-created", 1));

    private MarketplaceEventContract() {}

    public static int requireSupportedVersion(String eventType) {
        Objects.requireNonNull(eventType, "eventType");
        Matcher matcher = VERSIONED_TYPE.matcher(eventType);
        if (!matcher.matches()) {
            throw new IllegalArgumentException("Marketplace event type must include a numeric .vN suffix");
        }
        String baseType = eventType.substring(0, eventType.lastIndexOf(".v"));
        Integer supported = SUPPORTED.get(baseType);
        int actual = Integer.parseInt(matcher.group(1));
        if (supported == null || actual != supported) {
            throw new UnsupportedMarketplaceEventVersionException(eventType);
        }
        return actual;
    }

    public static void validateEnvelope(MarketplaceOutboxEvent event) {
        Objects.requireNonNull(event, "event");
        requireSupportedVersion(event.eventType());
        if (event.payloadJson().isBlank() || !event.payloadJson().stripLeading().startsWith("{")) {
            throw new IllegalArgumentException("Marketplace event payload must be a JSON object");
        }
    }
}
