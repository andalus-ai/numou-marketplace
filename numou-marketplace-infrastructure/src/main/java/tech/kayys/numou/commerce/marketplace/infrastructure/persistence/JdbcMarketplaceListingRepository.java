package tech.kayys.numou.commerce.marketplace.infrastructure.persistence;
import tech.kayys.numou.commerce.marketplace.application.port.MarketplaceListingRepository;
import tech.kayys.numou.commerce.marketplace.domain.*;
import javax.sql.DataSource; import java.sql.*; import java.time.Instant; import java.util.*;
/** PostgreSQL JDBC adapter. Updates use tenant + id + prior updated_at compare-and-swap. */
public final class JdbcMarketplaceListingRepository implements MarketplaceListingRepository {
 private final DataSource dataSource;
 public JdbcMarketplaceListingRepository(DataSource dataSource){this.dataSource=Objects.requireNonNull(dataSource);}
 public Optional<MarketplaceListing> findByTenantAndId(String tenantId,UUID id){
  String sql="SELECT id,tenant_id,seller_party_id,offering_id,price_book_id,title,description,status,created_at,updated_at FROM marketplace_listing WHERE tenant_id=? AND id=?";
  try(Connection c=dataSource.getConnection();PreparedStatement s=c.prepareStatement(sql)){s.setString(1,tenantId);s.setObject(2,id);try(ResultSet r=s.executeQuery()){return r.next()?Optional.of(map(r)):Optional.empty();}}
  catch(SQLException e){throw new MarketplacePersistenceException("Failed to load marketplace listing",e);}
 }
 public MarketplaceListing save(MarketplaceListing v,Instant expected){
  String sql=expected==null
   ?"INSERT INTO marketplace_listing(id,tenant_id,seller_party_id,offering_id,price_book_id,title,description,status,created_at,updated_at) VALUES(?,?,?,?,?,?,?,?,?,?)"
   :"UPDATE marketplace_listing SET seller_party_id=?,offering_id=?,price_book_id=?,title=?,description=?,status=?,updated_at=? WHERE tenant_id=? AND id=? AND updated_at=?";
  try(Connection c=dataSource.getConnection();PreparedStatement s=c.prepareStatement(sql)){
   if(expected==null){s.setObject(1,v.id());s.setString(2,v.tenantId());s.setString(3,v.sellerPartyId());s.setString(4,v.offeringId());s.setString(5,v.priceBookId());s.setString(6,v.title());s.setString(7,v.description());s.setString(8,v.status().name());s.setTimestamp(9,Timestamp.from(v.createdAt()));s.setTimestamp(10,Timestamp.from(v.updatedAt()));}
   else{s.setString(1,v.sellerPartyId());s.setString(2,v.offeringId());s.setString(3,v.priceBookId());s.setString(4,v.title());s.setString(5,v.description());s.setString(6,v.status().name());s.setTimestamp(7,Timestamp.from(v.updatedAt()));s.setString(8,v.tenantId());s.setObject(9,v.id());s.setTimestamp(10,Timestamp.from(expected));}
   if(s.executeUpdate()!=1)throw new MarketplaceOptimisticLockException("Listing changed concurrently or does not exist: "+v.id());return v;
  }catch(SQLException e){throw new MarketplacePersistenceException("Failed to save marketplace listing",e);}
 }
 private MarketplaceListing map(ResultSet r)throws SQLException{return new MarketplaceListing(r.getObject("id",UUID.class),r.getString("tenant_id"),r.getString("seller_party_id"),r.getString("offering_id"),r.getString("price_book_id"),r.getString("title"),r.getString("description"),MarketplaceListingStatus.valueOf(r.getString("status")),r.getTimestamp("created_at").toInstant(),r.getTimestamp("updated_at").toInstant());}
}
