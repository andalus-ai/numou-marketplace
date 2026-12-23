package tech.kayys.numou.commerce.marketplace.infrastructure.discovery;
import tech.kayys.numou.commerce.marketplace.application.port.MarketplaceDiscoveryPort;
import tech.kayys.numou.commerce.marketplace.domain.*;
import javax.sql.DataSource; import java.sql.*; import java.util.*;
/** PostgreSQL full-text adapter. Tenant is mandatory; only published listings of active storefronts are visible. */
public final class JdbcMarketplaceDiscoveryAdapter implements MarketplaceDiscoveryPort {
 private final DataSource dataSource;
 public JdbcMarketplaceDiscoveryAdapter(DataSource dataSource){this.dataSource=Objects.requireNonNull(dataSource);}
 public MarketplaceDiscoveryPage search(String tenant,MarketplaceDiscoveryQuery q){
  StringBuilder where=new StringBuilder(" WHERE p.tenant_id=?"); List<Object> args=new ArrayList<>(); args.add(tenant);
  if(q.text()!=null){where.append(" AND p.search_document @@ websearch_to_tsquery('simple', ?)");args.add(q.text());}
  if(q.categoryId()!=null){where.append(" AND p.category_id=?");args.add(q.categoryId());}
  if(q.sellerPartyId()!=null){where.append(" AND p.seller_party_id=?");args.add(q.sellerPartyId());}
  String order=switch(q.sort()){
   case NEWEST -> "p.published_at DESC,p.listing_id";
   case TITLE_ASC -> "p.title ASC,p.listing_id";
   case RELEVANCE -> q.text()==null?"p.published_at DESC,p.listing_id":"ts_rank(p.search_document,websearch_to_tsquery('simple',?)) DESC,p.published_at DESC,p.listing_id";
  };
  long total=count(where.toString(),args);
  String sql="SELECT p.listing_id,p.seller_party_id,p.title,p.summary,p.category_id,p.tags,p.storefront_slug,p.published_at FROM marketplace_listing_search p JOIN marketplace_listing l ON l.id=p.listing_id AND l.tenant_id=p.tenant_id AND l.status='PUBLISHED' JOIN marketplace_storefront sf ON sf.tenant_id=p.tenant_id AND sf.seller_party_id=p.seller_party_id AND sf.status='ACTIVE'"+where+" ORDER BY "+order+" LIMIT ? OFFSET ?";
  List<MarketplaceListingCard> items=new ArrayList<>();
  try(Connection c=dataSource.getConnection();PreparedStatement s=c.prepareStatement(sql)){
   int i=bind(s,args); if(q.text()!=null&&q.sort()==MarketplaceDiscoverySort.RELEVANCE)s.setString(i++,q.text());
   s.setInt(i++,q.pageSize());s.setLong(i,(long)q.page()*q.pageSize());
   try(ResultSet r=s.executeQuery()){while(r.next()){Array a=r.getArray("tags");List<String> tags=a==null?List.of():Arrays.asList((String[])a.getArray());items.add(new MarketplaceListingCard(r.getObject("listing_id",UUID.class),r.getString("seller_party_id"),r.getString("title"),r.getString("summary"),r.getString("category_id"),tags,r.getString("storefront_slug"),r.getTimestamp("published_at").toInstant()));}}
   return new MarketplaceDiscoveryPage(items,q.page(),q.pageSize(),total);
  }catch(SQLException e){throw new IllegalStateException("Marketplace discovery query failed",e);}
 }
 private long count(String where,List<Object> args){
  String sql="SELECT count(*) FROM marketplace_listing_search p JOIN marketplace_listing l ON l.id=p.listing_id AND l.tenant_id=p.tenant_id AND l.status='PUBLISHED' JOIN marketplace_storefront sf ON sf.tenant_id=p.tenant_id AND sf.seller_party_id=p.seller_party_id AND sf.status='ACTIVE'"+where;
  try(Connection c=dataSource.getConnection();PreparedStatement s=c.prepareStatement(sql)){bind(s,args);try(ResultSet r=s.executeQuery()){r.next();return r.getLong(1);}}
  catch(SQLException e){throw new IllegalStateException("Marketplace discovery count failed",e);}
 }
 private int bind(PreparedStatement s,List<Object> args)throws SQLException{int i=1;for(Object v:args)s.setObject(i++,v);return i;}
}
