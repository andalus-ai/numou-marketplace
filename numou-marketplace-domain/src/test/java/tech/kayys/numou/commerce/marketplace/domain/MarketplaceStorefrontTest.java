package tech.kayys.numou.commerce.marketplace.domain;
import static org.junit.jupiter.api.Assertions.*;
import java.time.Instant; import java.util.UUID; import org.junit.jupiter.api.Test;
class MarketplaceStorefrontTest {
 private final Instant created=Instant.parse("2026-01-01T00:00:00Z");
 private MarketplaceStorefront draft(){return new MarketplaceStorefront(UUID.randomUUID(),"tenant-a","seller-a","My-Shop","My Shop","Description",null,MarketplaceStorefrontStatus.DRAFT,created,created);}
 @Test void normalizesSlugAndTransitionsLifecycle(){
  var active=draft().activate(created.plusSeconds(1)); assertEquals("my-shop",active.slug());
  assertEquals(MarketplaceStorefrontStatus.ACTIVE,active.status());
  assertEquals(MarketplaceStorefrontStatus.SUSPENDED,active.suspend(created.plusSeconds(2)).status());
  assertEquals(MarketplaceStorefrontStatus.ARCHIVED,active.archive(created.plusSeconds(2)).status());
 }
 @Test void rejectsInvalidSlugAndIllegalTransition(){
  assertThrows(IllegalArgumentException.class,()->new MarketplaceStorefront(UUID.randomUUID(),"t","s","bad slug","Name","",null,MarketplaceStorefrontStatus.DRAFT,created,created));
  assertThrows(IllegalStateException.class,()->draft().suspend(created.plusSeconds(1)));
 }
}
