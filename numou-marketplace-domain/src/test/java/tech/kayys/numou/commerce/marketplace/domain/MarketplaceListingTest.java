package tech.kayys.numou.commerce.marketplace.domain;

import static org.junit.jupiter.api.Assertions.*;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class MarketplaceListingTest {
    private static final Instant CREATED = Instant.parse("2026-01-01T00:00:00Z");
    private MarketplaceListing draft() {
        return new MarketplaceListing(UUID.randomUUID(), "tenant-a", "seller-a", "offering-a",
                "price-book-a", "Listing", "Description", MarketplaceListingStatus.DRAFT, CREATED, CREATED);
    }
    @Test void publishesPausesAndArchives() {
        MarketplaceListing published = draft().publish(CREATED.plusSeconds(1));
        assertEquals(MarketplaceListingStatus.PUBLISHED, published.status());
        MarketplaceListing paused = published.pause(CREATED.plusSeconds(2));
        assertEquals(MarketplaceListingStatus.PAUSED, paused.status());
        assertEquals(MarketplaceListingStatus.PUBLISHED, paused.publish(CREATED.plusSeconds(3)).status());
        assertEquals(MarketplaceListingStatus.ARCHIVED, published.archive(CREATED.plusSeconds(4)).status());
    }
    @Test void rejectsInvalidTransitionsAndBackdatedChanges() {
        MarketplaceListing listing = draft();
        assertThrows(IllegalStateException.class, () -> listing.pause(CREATED.plusSeconds(1)));
        assertThrows(IllegalArgumentException.class, () -> listing.publish(CREATED.minusSeconds(1)));
    }
}
