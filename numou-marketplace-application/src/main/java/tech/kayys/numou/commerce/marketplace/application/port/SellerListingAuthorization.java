package tech.kayys.numou.commerce.marketplace.application.port;
/** Delegates seller authorization to Party/Identity and Access Control adapters. */
public interface SellerListingAuthorization {
    void requireCanManageListing(String tenantId, String actorPartyId, String sellerPartyId);
}
