package tech.kayys.numou.commerce.marketplace.application.port;
import tech.kayys.numou.commerce.marketplace.domain.MarketplaceListing;
import java.time.Instant; import java.util.Optional; import java.util.UUID;
/** save uses expectedUpdatedAt as a compare-and-swap token; null means insert. */
public interface MarketplaceListingRepository {
 Optional<MarketplaceListing> findByTenantAndId(String tenantId,UUID listingId);
 MarketplaceListing save(MarketplaceListing listing,Instant expectedUpdatedAt);
}
