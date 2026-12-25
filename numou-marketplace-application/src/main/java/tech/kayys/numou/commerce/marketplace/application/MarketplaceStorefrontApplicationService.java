package tech.kayys.numou.commerce.marketplace.application;
import tech.kayys.numou.commerce.marketplace.application.port.*; import tech.kayys.numou.commerce.marketplace.domain.*;
import java.time.Instant; import java.util.Objects; import java.util.UUID;
public final class MarketplaceStorefrontApplicationService {
 private final MarketplaceStorefrontRepository storefronts; private final MarketplaceTenantContext tenantContext; private final MarketplaceActorContext actorContext; private final SellerListingAuthorization authorization; private final MarketplaceLifecycleEventWriter lifecycleWriter;
 public MarketplaceStorefrontApplicationService(MarketplaceStorefrontRepository storefronts,MarketplaceTenantContext tenantContext,MarketplaceActorContext actorContext,SellerListingAuthorization authorization){this(storefronts,tenantContext,actorContext,authorization,null);}
 public MarketplaceStorefrontApplicationService(MarketplaceStorefrontRepository storefronts,MarketplaceTenantContext tenantContext,MarketplaceActorContext actorContext,SellerListingAuthorization authorization,MarketplaceLifecycleEventWriter lifecycleWriter){this.storefronts=Objects.requireNonNull(storefronts);this.tenantContext=Objects.requireNonNull(tenantContext);this.actorContext=Objects.requireNonNull(actorContext);this.authorization=Objects.requireNonNull(authorization);this.lifecycleWriter=lifecycleWriter;}
 public MarketplaceStorefront create(String sellerPartyId,String slug,String displayName,String description,String logoDocumentId,Instant now){
  String tenant=tenantContext.requiredTenantId(),actor=actorContext.requiredActorPartyId();authorization.requireCanManageListing(tenant,actor,sellerPartyId);
  if(storefronts.findByTenantAndSeller(tenant,sellerPartyId).isPresent())throw new IllegalStateException("Seller already has a storefront in this tenant");
  MarketplaceStorefront candidate=new MarketplaceStorefront(UUID.randomUUID(),tenant,sellerPartyId,slug,displayName,description,logoDocumentId,MarketplaceStorefrontStatus.DRAFT,now,now);
  if(storefronts.existsByTenantAndSlug(tenant,candidate.slug(),null))throw new IllegalStateException("Storefront slug is already in use");
  return storefronts.save(candidate,null);
 }
 public MarketplaceStorefront activate(UUID id,Instant now){return transition(id,now,Action.ACTIVATE);}
 public MarketplaceStorefront suspend(UUID id,Instant now){return transition(id,now,Action.SUSPEND);}
 public MarketplaceStorefront archive(UUID id,Instant now){return transition(id,now,Action.ARCHIVE);}
 private MarketplaceStorefront transition(UUID id,Instant now,Action action){
  Objects.requireNonNull(id,"storefrontId");Objects.requireNonNull(now,"now");String tenant=tenantContext.requiredTenantId(),actor=actorContext.requiredActorPartyId();
  MarketplaceStorefront current=storefronts.findByTenantAndId(tenant,id).orElseThrow(()->new IllegalArgumentException("Storefront not found"));authorization.requireCanManageListing(tenant,actor,current.sellerPartyId());
  MarketplaceStorefront changed=switch(action){case ACTIVATE->current.activate(now);case SUSPEND->current.suspend(now);case ARCHIVE->current.archive(now);};
  if(lifecycleWriter!=null){String eventType=switch(action){case ACTIVATE->"marketplace.storefront.activated.v1";case SUSPEND->"marketplace.storefront.suspended.v1";case ARCHIVE->"marketplace.storefront.archived.v1";};return lifecycleWriter.saveStorefront(changed,current.updatedAt(),eventType);}
  return storefronts.save(changed,current.updatedAt());
 }
 private enum Action{ACTIVATE,SUSPEND,ARCHIVE}
}
