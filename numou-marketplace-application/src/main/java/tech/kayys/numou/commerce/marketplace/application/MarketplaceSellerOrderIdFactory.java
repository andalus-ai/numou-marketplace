package tech.kayys.numou.commerce.marketplace.application;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

/** One canonical deterministic seller-order identity function shared by checkout entry points. */
public final class MarketplaceSellerOrderIdFactory {
    private MarketplaceSellerOrderIdFactory() { }

    public static UUID forSeller(String tenantId, UUID cartId, String sellerPartyId) {
        if (tenantId == null || tenantId.isBlank()) throw new IllegalArgumentException("tenantId is required");
        if (cartId == null) throw new IllegalArgumentException("cartId is required");
        if (sellerPartyId == null || sellerPartyId.isBlank())
            throw new IllegalArgumentException("sellerPartyId is required");
        String key = "marketplace-seller-order:v1:" + tenantId.trim() + ":" + cartId + ":" + sellerPartyId.trim();
        return UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8));
    }
}
