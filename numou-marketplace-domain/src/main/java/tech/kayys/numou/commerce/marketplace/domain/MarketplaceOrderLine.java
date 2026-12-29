package tech.kayys.numou.commerce.marketplace.domain;

import java.math.BigDecimal;

/** Immutable commercial line snapshot; selected configuration remains owned by Configuration. */
public record MarketplaceOrderLine(
        String lineId,
        String productId,
        String offeringId,
        String sellerId,
        String description,
        BigDecimal quantity,
        String unit,
        BigDecimal unitPrice,
        String currency,
        String configurationRef) {

    /** Backwards-compatible constructor for non-configurable lines. */
    public MarketplaceOrderLine(String lineId, String productId, String offeringId, String sellerId,
            String description, BigDecimal quantity, String unit, BigDecimal unitPrice, String currency) {
        this(lineId, productId, offeringId, sellerId, description, quantity, unit, unitPrice, currency, null);
    }

    public MarketplaceOrderLine {
        lineId = required(lineId, "lineId");
        productId = required(productId, "productId");
        offeringId = required(offeringId, "offeringId");
        sellerId = required(sellerId, "sellerId");
        description = required(description, "description");
        if (quantity == null || quantity.signum() <= 0) throw new IllegalArgumentException("quantity must be positive");
        if (unitPrice == null || unitPrice.signum() < 0) throw new IllegalArgumentException("unitPrice cannot be negative");
        unit = required(unit, "unit");
        currency = required(currency, "currency").toUpperCase(java.util.Locale.ROOT);
        if (!currency.matches("[A-Z]{3}")) throw new IllegalArgumentException("currency must be a three-letter code");
        if (configurationRef != null && configurationRef.isBlank())
            throw new IllegalArgumentException("configurationRef cannot be blank");
        if (configurationRef != null) configurationRef = configurationRef.trim();
        if (configurationRef != null && configurationRef.length() > 200)
            throw new IllegalArgumentException("configurationRef cannot exceed 200 characters");
    }

    private static String required(String value, String name) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(name + " is required");
        return value.trim();
    }
}
