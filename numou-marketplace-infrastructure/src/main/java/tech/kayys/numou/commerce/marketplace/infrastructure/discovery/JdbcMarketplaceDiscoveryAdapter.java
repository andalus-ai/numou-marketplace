package tech.kayys.numou.commerce.marketplace.infrastructure.discovery;
import tech.kayys.numou.commerce.marketplace.application.port.MarketplaceDiscoveryPort;
import tech.kayys.numou.commerce.marketplace.domain.*;
import javax.sql.DataSource; import java.sql.*; import java.util.*;
/** PostgreSQL full-text adapter. Tenant is mandatory and always bound separately from user filters. */
public final class JdbcMarketplaceDiscoveryAdapter implements MarketplaceDiscoveryPort {
 private final DataSource dataSource; public JdbcMarketplaceDiscoveryAdapter(DataSource dataSource){this.dataSource=Objects.requireNonNull(dataSource);}
 public MarketplaceDiscoveryPage search(String tenant,MarketplaceDiscoveryQuery q){
  StringBuilder where=new StringBuilder(" WHERE tenant_id=?");List<Object> args=new ArrayList<>();args.add(tenant);
  if(q.text()!=null){where.append(" AND search_document @@ websearch_to_tsquery('simple', ?)");args.add(q.text());}
  if(q.categoryId()!=null){where.append(" AND category_id=?");args.add(q.categoryId());}
  if(q.sellerPartyId()!=null){where.append(" AND seller_party_id=?");args.add(q.sellerPartyId());}
  String order=switch(q.sort()){case NEWEST->"published_at DESC, listing_id";case TITLE_ASC->"title ASC, listing_id";case RELEVANCE->q.text()==null?"published_at DESC, listing_id":"ts_rank(search_document, websearch_to_tsquery('simple', ?)) DESC, published_at DESC, listing_id";};
  long total=count(where.toString(),args,q.text()!=null&&q.sort()==MarketplaceDiscoverySort.RELEVANCE);
  String sql="SELECT listing_id,seller_party_id,title,summary,category_id,tags,storefront_slug,published_at FROM marketplace_listing_search"+where+" ORDER BY "+order+" LIMIT ? OFFSET ?";
  List<MarketplaceListingCard> items=new ArrayList<>();
  try(Connection c=dataSource.getConnection();PreparedStatement s=c.prepareStatement(sql)){int i=bind(s,args);if(q.text()!=null&&q.sort()==MarketplaceDiscoverySort.RELEVANCE)s.setString(i++,q.text());s.setInt(i++,q.pageSize());s.setLong(i,(long)q.page()*q.pageSize());try(ResultSet r=s.executeQuery()){while(r.next()){Array a=r.getArray("tags");List<String> tags=a==null?List.of():Arrays.asList((String[])a.getArray());items.add(new MarketplaceListingCard(r.getObject("listing_id",UUID.class),r.getString("seller_party_id"),r.getString("title"),r.getString("summary"),r.getString("category_id"),tags,r.getString("storefront_slug"),r.getTimestamp("published_at").toInstant()));}}return new MarketplaceDiscoveryPage(items,q.page(),q.pageSize(),total);}
  catch(SQLException e){throw new IllegalStateException("Marketplace discovery query failed",e);}
 }
 private long count(String where,List<Object> args,boolean unused){String sql="SELECT count(*) FROM marketplace_listing_search"+where;try(Connection c=dataSource.getConnection();PreparedStatement s=c.prepareStatement(sql)){bind(s,args);try(ResultSet r=s.executeQuery()){r.next();return r.getLong(1);}}catch(SQLException e){throw new IllegalStateException("Marketplace discovery count failed",e);}}
 private int bind(PreparedStatement s,List<Object> args)throws SQLException{int i=1;for(Object v:args)s.setObject(i++,v);return i;}
}
