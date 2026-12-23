package tech.kayys.numou.commerce.marketplace.application.port;
import tech.kayys.numou.commerce.marketplace.domain.MarketplaceStorefront;
import java.time.Instant; import java.util.Optional; import java.util.UUID;
public interface MarketplaceStorefrontRepository {
 Optional<MarketplaceStorefront> findByTenantAndId(String tenantId,UUID id);
 Optional<MarketplaceStorefront> findByTenantAndSeller(String tenantId,String sellerPartyId);
 boolean existsByTenantAndSlug(String tenantId,String slug,UUID excludingId);
/** expectedUpdatedAt null means insert; otherwise compare-and-swap update. */
 MarketplaceStorefront save(MarketplaceStorefront storefront,Instant expectedUpdatedAt);
}
