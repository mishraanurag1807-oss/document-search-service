package com.example.searchservice.api.search;

/**
 * Optional narrowing filters shared by every search mode.
 *
 * visibleTo and (principalId + role) are two different arrangements for the
 * same underlying ACL data, chosen deliberately for their different cost:
 * visibleTo hits a flat top-level keyword field (viewerPrincipalIds) — a
 * cheap term filter, used for the common case ("can this principal see the
 * document at all"). principalId + role together hit a `nested` query
 * against the permissions field — more expensive (Elasticsearch stores each
 * nested object as a separate hidden Lucene document and joins them back at
 * query time), reserved for the rarer, more precise case ("does this
 * principal specifically have this exact role"), which cannot be answered
 * correctly with plain top-level arrays because a flat principalIds array
 * and a flat roles array would let a query incorrectly match
 * principal-A/roleX against principal-B/roleY. See ARCHITECTURE.md
 * "Nested field" for the full trade-off.
 */
public record SearchFilters(String tag, String visibleTo, String principalId, String role) {

    public static final SearchFilters NONE = new SearchFilters(null, null, null, null);

    public boolean hasNestedPermissionFilter() {
        return principalId != null && !principalId.isBlank() && role != null && !role.isBlank();
    }
}
