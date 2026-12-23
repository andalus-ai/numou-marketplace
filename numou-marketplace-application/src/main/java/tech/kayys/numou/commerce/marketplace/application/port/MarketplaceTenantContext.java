package tech.kayys.numou.commerce.marketplace.application.port;
/** Tenant identity from authenticated execution context, never request data. */
public interface MarketplaceTenantContext { String requiredTenantId(); }
