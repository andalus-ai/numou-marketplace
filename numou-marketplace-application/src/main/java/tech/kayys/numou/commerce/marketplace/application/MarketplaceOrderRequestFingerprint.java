package tech.kayys.numou.commerce.marketplace.application;

import tech.kayys.numou.commerce.marketplace.domain.MarketplaceOrderLine;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;

/** Canonical SHA-256 fingerprint of the semantic order request. */
public final class MarketplaceOrderRequestFingerprint {
    private MarketplaceOrderRequestFingerprint() { }

    public static String calculate(String tenantId, String buyerId, String currency,
                                   List<MarketplaceOrderLine> lines) {
        return calculate(tenantId, buyerId, currency, lines, null, null);
    }

    public static String calculate(String tenantId, String buyerId, String currency,
            List<MarketplaceOrderLine> lines, String pricingQuoteId, String inventoryReservationId) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            field(digest, tenantId);
            field(digest, buyerId);
            field(digest, currency.toUpperCase(java.util.Locale.ROOT));
            field(digest, pricingQuoteId == null ? "" : pricingQuoteId);
            field(digest, inventoryReservationId == null ? "" : inventoryReservationId);
            digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(lines.size()).array());
            for (MarketplaceOrderLine line : lines) {
                field(digest, line.lineId());
                field(digest, line.productId());
                field(digest, line.offeringId());
                field(digest, line.sellerId());
                field(digest, line.description());
                field(digest, decimal(line.quantity()));
                field(digest, line.unit());
                field(digest, decimal(line.unitPrice()));
                field(digest, line.currency());
                // Preserve the pre-configuration fingerprint for legacy/simple lines.
                if (line.configurationRef() != null) {
                    field(digest, "configurationRef");
                    field(digest, line.configurationRef());
                }
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is required by the Java runtime", impossible);
        }
    }

    private static String decimal(BigDecimal value) { return value.stripTrailingZeros().toPlainString(); }
    private static void field(MessageDigest digest, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(bytes.length).array());
        digest.update(bytes);
    }
}
