package tech.kayys.numou.commerce.marketplace.infrastructure.persistence;
import tech.kayys.numou.commerce.marketplace.application.port.MarketplaceStorefrontRepository;
import tech.kayys.numou.commerce.marketplace.domain.*;
import javax.sql.DataSource; import java.sql.*; import java.time.Instant; import java.util.*;
public final class JdbcMarketplaceStorefrontRepository implements MarketplaceStorefrontRepository {
 private final DataSource dataSource; public JdbcMarketplaceStorefrontRepository(DataSource dataSource){this.dataSource=Objects.requireNonNull(dataSource);}
 public Optional<MarketplaceStorefront> findByTenantAndId(String tenant,UUID id){return one("SELECT * FROM marketplace_storefront WHERE tenant_id=? AND id=?",tenant,id.toString());}
 public Optional<MarketplaceStorefront> findByTenantAndSeller(String tenant,String seller){return one("SELECT * FROM marketplace_storefront WHERE tenant_id=? AND seller_party_id=?",tenant,seller);}
 private Optional<MarketplaceStorefront> one(String sql,String tenant,String value){try(Connection c=dataSource.getConnection();PreparedStatement s=c.prepareStatement(sql)){s.setString(1,tenant);if(sql.contains("id=?"))s.setObject(2,UUID.fromString(value));else s.setString(2,value);try(ResultSet r=s.executeQuery()){return r.next()?Optional.of(map(r)):Optional.empty();}}catch(SQLException e){throw new MarketplacePersistenceException("Failed to load marketplace storefront",e);}}
 public boolean existsByTenantAndSlug(String tenant,String slug,UUID excluding){String sql="SELECT 1 FROM marketplace_storefront WHERE tenant_id=? AND slug=? AND (? IS NULL OR id<>?)";try(Connection c=dataSource.getConnection();PreparedStatement s=c.prepareStatement(sql)){s.setString(1,tenant);s.setString(2,slug);s.setObject(3,excluding);s.setObject(4,excluding);try(ResultSet r=s.executeQuery()){return r.next();}}catch(SQLException e){throw new MarketplacePersistenceException("Failed to check storefront slug",e);}}
 public MarketplaceStorefront save(MarketplaceStorefront v,Instant expected){
  String sql=expected==null?"INSERT INTO marketplace_storefront(id,tenant_id,seller_party_id,slug,display_name,description,logo_document_id,status,created_at,updated_at) VALUES(?,?,?,?,?,?,?,?,?,?)":"UPDATE marketplace_storefront SET slug=?,display_name=?,description=?,logo_document_id=?,status=?,updated_at=? WHERE tenant_id=? AND id=? AND updated_at=?";
  try(Connection c=dataSource.getConnection();PreparedStatement s=c.prepareStatement(sql)){
   if(expected==null){s.setObject(1,v.id());s.setString(2,v.tenantId());s.setString(3,v.sellerPartyId());s.setString(4,v.slug());s.setString(5,v.displayName());s.setString(6,v.description());s.setString(7,v.logoDocumentId());s.setString(8,v.status().name());s.setTimestamp(9,Timestamp.from(v.createdAt()));s.setTimestamp(10,Timestamp.from(v.updatedAt()));}
   else{s.setString(1,v.slug());s.setString(2,v.displayName());s.setString(3,v.description());s.setString(4,v.logoDocumentId());s.setString(5,v.status().name());s.setTimestamp(6,Timestamp.from(v.updatedAt()));s.setString(7,v.tenantId());s.setObject(8,v.id());s.setTimestamp(9,Timestamp.from(expected));}
   if(s.executeUpdate()!=1)throw new MarketplaceOptimisticLockException("Storefront changed concurrently or does not exist: "+v.id());return v;
  }catch(SQLException e){throw new MarketplacePersistenceException("Failed to save marketplace storefront",e);}
 }
 private MarketplaceStorefront map(ResultSet r)throws SQLException{return new MarketplaceStorefront(r.getObject("id",UUID.class),r.getString("tenant_id"),r.getString("seller_party_id"),r.getString("slug"),r.getString("display_name"),r.getString("description"),r.getString("logo_document_id"),MarketplaceStorefrontStatus.valueOf(r.getString("status")),r.getTimestamp("created_at").toInstant(),r.getTimestamp("updated_at").toInstant());}
}
