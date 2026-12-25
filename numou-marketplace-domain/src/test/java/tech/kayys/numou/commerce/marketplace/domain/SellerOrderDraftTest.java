package tech.kayys.numou.commerce.marketplace.domain;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class SellerOrderDraftTest {
    private MarketplaceCartLine line(String seller) {
        return new MarketplaceCartLine(UUID.randomUUID(), "offering-1", seller, "quote-1", 1);
    }

    @Test
    void normalizesSellerAndAcceptsOnlyLinesForThatSeller() {
        SellerOrderDraft draft = new SellerOrderDraft(UUID.randomUUID(), " seller-a ", List.of(line("seller-a")));
        assertEquals("seller-a", draft.sellerPartyId());
        assertEquals(1, draft.lines().size());
    }

    @Test
    void rejectsMixedSellerLinesAndEmptyOrders() {
        assertThrows(IllegalArgumentException.class, () -> new SellerOrderDraft(
                UUID.randomUUID(), "seller-a", List.of(line("seller-a"), line("seller-b"))));
        assertThrows(IllegalArgumentException.class, () -> new SellerOrderDraft(
                UUID.randomUUID(), "seller-a", List.of()));
    }
}
