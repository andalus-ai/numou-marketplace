package tech.kayys.numou.commerce.marketplace.application;
import tech.kayys.numou.commerce.marketplace.application.port.*;
import tech.kayys.numou.commerce.marketplace.domain.*;
import java.util.Objects;

/** Public read use case; tenant scope is always derived from trusted context. */
public final class MarketplaceDiscoveryApplicationService {
 private final MarketplaceDiscoveryPort discovery; private final MarketplaceDiscoveryContext context;
 public MarketplaceDiscoveryApplicationService(MarketplaceDiscoveryPort discovery,MarketplaceDiscoveryContext context){this.discovery=Objects.requireNonNull(discovery);this.context=Objects.requireNonNull(context);}
 public MarketplaceDiscoveryPage search(MarketplaceDiscoveryQuery query){
  Objects.requireNonNull(query,"query"); String tenant=context.requiredTenantId();
  if(tenant==null||tenant.isBlank()) throw new IllegalStateException("Trusted marketplace tenant is required");
  return discovery.search(tenant,query);
 }
}
