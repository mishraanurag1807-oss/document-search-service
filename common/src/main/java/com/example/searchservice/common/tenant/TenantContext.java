package com.example.searchservice.common.tenant;

/**
 * Request-scoped holder for the resolved tenant id, set by the
 * tenant-resolution filter as soon as X-Tenant-Id is validated against the
 * tenant registry, and read by every repository/query builder downstream
 * so tenant isolation can't be forgotten in an individual query.
 */
public final class TenantContext {

    private static final ThreadLocal<String> CURRENT_TENANT = new ThreadLocal<>();

    private TenantContext() {
    }

    public static void set(String tenantId) {
        CURRENT_TENANT.set(tenantId);
    }

    public static String get() {
        String tenantId = CURRENT_TENANT.get();
        if (tenantId == null) {
            throw new IllegalStateException("No tenant resolved on this thread");
        }
        return tenantId;
    }

    public static void clear() {
        CURRENT_TENANT.remove();
    }
}
