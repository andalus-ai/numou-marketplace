package tech.kayys.numou.commerce.marketplace.application;
import tech.kayys.numou.commerce.marketplace.application.port.*;
import tech.kayys.numou.commerce.marketplace.domain.MarketplaceListing;
import java.time.Instant; import java.util.Objects; import java.util.UUID;
public final class MarketplaceListingApplicationService {
 private final MarketplaceListingRepository listings; private final MarketplaceTenantContext tenantContext; private final MarketplaceActorContext actorContext; private final SellerListingAuthorization authorization; private final MarketplaceLifecycleEventWriter lifecycleWriter;
 public MarketplaceListingApplicationService(MarketplaceListingRepository listings,MarketplaceTenantContext tenantContext,MarketplaceActorContext actorContext,SellerListingAuthorization authorization){this(listings,tenantContext,actorContext,authorization,null);}
 public MarketplaceListingApplicationService(MarketplaceListingRepository listings,MarketplaceTenantContext tenantContext,MarketplaceActorContext actorContext,SellerListingAuthorization authorization,MarketplaceLifecycleEventWriter lifecycleWriter){this.listings=Objects.requireNonNull(listings);this.tenantContext=Objects.requireNonNull(tenantContext);this.actorContext=Objects.requireNonNull(actorContext);this.authorization=Objects.requireNonNull(authorization);this.lifecycleWriter=lifecycleWriter;}
 public MarketplaceListing publish(UUID id,Instant now){return transition(id,now,Action.PUBLISH);}
 public MarketplaceListing pause(UUID id,Instant now){return transition(id,now,Action.PAUSE);}
 public MarketplaceListing archive(UUID id,Instant now){return transition(id,now,Action.ARCHIVE);}
 private MarketplaceListing transition(UUID id,Instant now,Action action){
  Objects.requireNonNull(id,"listingId");Objects.requireNonNull(now,"now");String tenant=tenantContext.requiredTenantId(),actor=actorContext.requiredActorPartyId();
  MarketplaceListing current=listings.findByTenantAndId(tenant,id).orElseThrow(()->new IllegalArgumentException("Listing not found"));
  authorization.requireCanManageListing(tenant,actor,current.sellerPartyId());
  MarketplaceListing changed=switch(action){case PUBLISH->current.publish(now);case PAUSE->current.pause(now);case ARCHIVE->current.archive(now);};
  if(lifecycleWriter!=null){String eventType=switch(action){case PUBLISH->"marketplace.listing.published.v1";case PAUSE->"marketplace.listing.paused.v1";case ARCHIVE->"marketplace.listing.archived.v1";};return lifecycleWriter.saveListing(changed,current.updatedAt(),eventType);}
  return listings.save(changed,current.updatedAt());
 }
 private enum Action{PUBLISH,PAUSE,ARCHIVE}
}
