package tech.kayys.numou.commerce.marketplace.domain;
import static org.junit.jupiter.api.Assertions.*; import org.junit.jupiter.api.Test;
class MarketplaceDiscoveryQueryTest {
 @Test void normalizesFiltersAndDefaultsSort(){var q=new MarketplaceDiscoveryQuery(" coffee ",null," seller-1 ",null,0,20);assertEquals("coffee",q.text());assertEquals("seller-1",q.sellerPartyId());assertEquals(MarketplaceDiscoverySort.RELEVANCE,q.sort());}
 @Test void boundsPageSize(){assertThrows(IllegalArgumentException.class,()->new MarketplaceDiscoveryQuery(null,null,null,null,0,101));assertThrows(IllegalArgumentException.class,()->new MarketplaceDiscoveryQuery(null,null,null,null,-1,10));}
}
