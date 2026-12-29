package tech.kayys.numou.commerce.marketplace.domain;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;

/** Buyer cart; may span sellers but never creates a cross-seller order. */
public record MarketplaceCart(
        UUID id,
        String tenantId,
        String buyerPartyId,
        List<MarketplaceCartLine> lines,
        MarketplaceCartStatus status,
        Instant createdAt,
        Instant updatedAt,
        String checkoutIdempotencyKey) {

    /** Backwards-compatible constructor for carts created before checkout-key binding. */
    public MarketplaceCart(UUID id, String tenantId, String buyerPartyId, List<MarketplaceCartLine> lines,
            MarketplaceCartStatus status, Instant createdAt, Instant updatedAt) {
        this(id, tenantId, buyerPartyId, lines, status, createdAt, updatedAt, null);
    }

    public MarketplaceCart {
        Objects.requireNonNull(id, "id is required");
        tenantId = required(tenantId, "tenantId");
        buyerPartyId = required(buyerPartyId, "buyerPartyId");
        lines = List.copyOf(Objects.requireNonNull(lines, "lines are required"));
        Objects.requireNonNull(status, "status is required");
        Objects.requireNonNull(createdAt, "createdAt is required");
        Objects.requireNonNull(updatedAt, "updatedAt is required");
        checkoutIdempotencyKey = optional(checkoutIdempotencyKey, "checkoutIdempotencyKey");
        if (status == MarketplaceCartStatus.ACTIVE && checkoutIdempotencyKey != null)
            throw new IllegalArgumentException("active carts cannot be bound to a checkout attempt");
        if (updatedAt.isBefore(createdAt)) throw new IllegalArgumentException("updatedAt cannot precede createdAt");
        if (status == MarketplaceCartStatus.CHECKOUT_PENDING || status == MarketplaceCartStatus.CHECKED_OUT) {
            if (lines.isEmpty()) throw new IllegalArgumentException("checkout cart must not be empty");
        }
        long uniqueListings = lines.stream().map(MarketplaceCartLine::listingId).distinct().count();
        if (uniqueListings != lines.size()) throw new IllegalArgumentException("cart may contain only one line per listing");
    }

    public MarketplaceCart addLine(MarketplaceCartLine line, Instant now) {
        requireActive();
        Objects.requireNonNull(line, "line is required");
        List<MarketplaceCartLine> changed = new ArrayList<>(lines);
        int existing = indexOf(line.listingId());
        if (existing >= 0) {
            MarketplaceCartLine current = changed.get(existing);
            if (!current.sellerPartyId().equals(line.sellerPartyId())
                    || !current.offeringId().equals(line.offeringId()))
                throw new IllegalArgumentException("listing identity cannot change within an existing cart line");
            if (!current.priceQuoteId().equals(line.priceQuoteId()))
                throw new IllegalArgumentException("price quote changed; refresh the existing cart line explicitly");
            if (!Objects.equals(current.configurationRef(), line.configurationRef()))
                throw new IllegalArgumentException("configuration changed; replace the existing cart line explicitly");
            changed.set(existing, current.withQuantity(Math.addExact(current.quantity(), line.quantity())));
        } else {
            changed.add(line);
        }
        return revise(changed, status, now);
    }

    /**
     * Explicitly refreshes the selected quote/configuration snapshot without changing
     * listing, offering, or seller identity. This is the only way to replace a cart
     * line's configuration reference after it has been added.
     */
    public MarketplaceCart replaceLine(MarketplaceCartLine replacement, Instant now) {
        requireActive();
        Objects.requireNonNull(replacement, "replacement is required");
        List<MarketplaceCartLine> changed = new ArrayList<>(lines);
        int index = indexOf(replacement.listingId());
        if (index < 0) throw new IllegalArgumentException("listing not found in cart");
        MarketplaceCartLine current = changed.get(index);
        if (!current.offeringId().equals(replacement.offeringId())
                || !current.sellerPartyId().equals(replacement.sellerPartyId()))
            throw new IllegalArgumentException("listing, offering, and seller identity cannot change within a cart line");
        if (!Objects.equals(current.configurationRef(), replacement.configurationRef())
                && current.priceQuoteId().equals(replacement.priceQuoteId()))
            throw new IllegalArgumentException("configuration change requires a refreshed price quote");
        changed.set(index, replacement);
        return revise(changed, status, now);
    }

    public MarketplaceCart changeQuantity(UUID listingId, int quantity, Instant now) {
        requireActive();
        Objects.requireNonNull(listingId, "listingId");
        if (quantity < 1) throw new IllegalArgumentException("quantity must be positive");
        List<MarketplaceCartLine> changed = new ArrayList<>(lines);
        int index = indexOf(listingId);
        if (index < 0) throw new IllegalArgumentException("listing not found in cart");
        changed.set(index, changed.get(index).withQuantity(quantity));
        return revise(changed, status, now);
    }

    public MarketplaceCart removeLine(UUID listingId, Instant now) {
        requireActive();
        Objects.requireNonNull(listingId, "listingId");
        List<MarketplaceCartLine> changed = new ArrayList<>(lines);
        if (!changed.removeIf(line -> line.listingId().equals(listingId)))
            throw new IllegalArgumentException("listing not found in cart");
        return revise(changed, status, now);
    }

    public MarketplaceCart beginCheckout(Instant now) {
        return beginCheckout(now, null);
    }

    public MarketplaceCart beginCheckout(Instant now, String idempotencyKey) {
        requireActive();
        if (lines.isEmpty()) throw new IllegalStateException("cannot checkout an empty cart");
        return revise(lines, MarketplaceCartStatus.CHECKOUT_PENDING, now,
                optional(idempotencyKey, "checkoutIdempotencyKey"));
    }

    public CheckoutPlan createCheckoutPlan(Function<String, UUID> orderIdFactory) {
        if (status != MarketplaceCartStatus.CHECKOUT_PENDING)
            throw new IllegalStateException("cart must be checkout pending");
        return createPlan(orderIdFactory);
    }

    /** Rebuilds a completed cart's plan only for replay of its bound checkout attempt. */
    public CheckoutPlan createCheckoutPlanForReplay(Function<String, UUID> orderIdFactory) {
        if (status != MarketplaceCartStatus.CHECKED_OUT)
            throw new IllegalStateException("only checked-out carts can replay a completed plan");
        return createPlan(orderIdFactory);
    }

    private CheckoutPlan createPlan(Function<String, UUID> orderIdFactory) {
        Objects.requireNonNull(orderIdFactory, "orderIdFactory");
        List<SellerOrderDraft> orders = lines.stream()
                .collect(java.util.stream.Collectors.groupingBy(
                        MarketplaceCartLine::sellerPartyId,
                        java.util.TreeMap::new,
                        java.util.stream.Collectors.toList()))
                .entrySet().stream()
                .map(entry -> new SellerOrderDraft(
                        Objects.requireNonNull(orderIdFactory.apply(entry.getKey()), "generated orderId"),
                        entry.getKey(), entry.getValue()))
                .toList();
        return new CheckoutPlan(id, tenantId, buyerPartyId, orders);
    }

    public MarketplaceCart completeCheckout(Instant now) {
        if (status != MarketplaceCartStatus.CHECKOUT_PENDING)
            throw new IllegalStateException("only checkout-pending carts can be completed");
        return revise(lines, MarketplaceCartStatus.CHECKED_OUT, now);
    }

    public MarketplaceCart abandon(Instant now) {
        if (status == MarketplaceCartStatus.CHECKED_OUT || status == MarketplaceCartStatus.ABANDONED)
            throw new IllegalStateException("cart cannot be abandoned from " + status);
        return revise(lines, MarketplaceCartStatus.ABANDONED, now);
    }

    private void requireActive() {
        if (status != MarketplaceCartStatus.ACTIVE)
            throw new IllegalStateException("cart is not mutable from " + status);
    }

    private int indexOf(UUID listingId) {
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).listingId().equals(listingId)) return i;
        }
        return -1;
    }

    private MarketplaceCart revise(List<MarketplaceCartLine> nextLines, MarketplaceCartStatus nextStatus, Instant now) {
        Objects.requireNonNull(now, "now is required");
        if (now.isBefore(updatedAt)) throw new IllegalArgumentException("change time cannot precede updatedAt");
        return revise(nextLines, nextStatus, now, checkoutIdempotencyKey);
    }

    private MarketplaceCart revise(List<MarketplaceCartLine> nextLines, MarketplaceCartStatus nextStatus,
                                   Instant now, String nextCheckoutKey) {
        Objects.requireNonNull(now, "now is required");
        if (now.isBefore(updatedAt)) throw new IllegalArgumentException("change time cannot precede updatedAt");
        return new MarketplaceCart(id, tenantId, buyerPartyId, nextLines, nextStatus,
                createdAt, now, nextCheckoutKey);
    }

    private static String optional(String value, String name) {
        if (value == null) return null;
        if (value.isBlank()) throw new IllegalArgumentException(name + " cannot be blank");
        String normalized = value.trim();
        if (normalized.length() > 200) throw new IllegalArgumentException(name + " cannot exceed 200 characters");
        return normalized;
    }

    private static String required(String value, String name) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(name + " is required");
        return value.trim();
    }
}
