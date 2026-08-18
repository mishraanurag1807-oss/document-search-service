CREATE TABLE tenants (
    tenant_id             VARCHAR(64) PRIMARY KEY,
    name                  VARCHAR(255) NOT NULL,
    active                BOOLEAN NOT NULL DEFAULT TRUE,
    rate_limit_per_second INTEGER NOT NULL DEFAULT 20,
    created_at            TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- Hash-partitioned by tenant_id: at 10M+ documents a single unpartitioned
-- table's indexes stop fitting comfortably in memory and vacuum/autovacuum
-- cost grows with total table size regardless of how narrow a query's
-- tenant scope is. Hash partitioning spreads rows (and their indexes)
-- across N physically separate tables while every query already carries a
-- tenant_id predicate, so the planner prunes to a single partition per
-- query for free. 8 partitions is a starting point sized for "keep each
-- partition comfortably sized as tenant count grows", not a target number;
-- MODULUS is not cheap to change later (needs a partition split/migration,
-- not a config flag), so production sizing needs real cardinality/volume
-- numbers before committing to a modulus, not a guess.
--
-- Postgres requires the partition key to be part of EVERY PRIMARY KEY/UNIQUE
-- constraint on a partitioned table -- not just the PK, any unique
-- constraint at all (confirmed the hard way: a separate UNIQUE(id), added
-- so child tables could FK to `id` alone, was rejected with "unique
-- constraint on partitioned table must include all partitioning columns").
-- The PK here is therefore (id, tenant_id), not id alone. The JPA entity
-- still maps id as its sole @Id (see common/entity/Document.java) --
-- Hibernate's ddl-auto=validate checks column existence/types, not exact
-- constraint shape, so this doesn't require any Java-side change.
--
-- The real consequence: document_tags/document_permissions can no longer
-- have a simple `document_id REFERENCES documents(id)` FK, because that
-- would need a matching unique constraint on `id` alone, which Postgres
-- won't allow here. The fully-correct fix is a composite FK
-- (document_id, tenant_id) REFERENCES documents(id, tenant_id), carrying
-- tenant_id into every child row. Skipped here deliberately: documents are
-- only ever soft-deleted (status=DELETED, see DocumentService.delete) --
-- never hard-deleted -- so the ON DELETE CASCADE that FK would provide is
-- dead code in this system as it stands today. document_tags/
-- document_permissions.document_id are plain indexed UUID columns with no
-- DB-enforced FK; referential integrity for them is maintained at the
-- application layer instead. Revisit if hard deletes are ever introduced.
CREATE TABLE documents (
    id          UUID NOT NULL,
    tenant_id   VARCHAR(64) NOT NULL REFERENCES tenants (tenant_id),
    title       VARCHAR(1024) NOT NULL,
    content     TEXT NOT NULL,
    status      VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (id, tenant_id)
) PARTITION BY HASH (tenant_id);

CREATE TABLE documents_p0 PARTITION OF documents FOR VALUES WITH (MODULUS 8, REMAINDER 0);
CREATE TABLE documents_p1 PARTITION OF documents FOR VALUES WITH (MODULUS 8, REMAINDER 1);
CREATE TABLE documents_p2 PARTITION OF documents FOR VALUES WITH (MODULUS 8, REMAINDER 2);
CREATE TABLE documents_p3 PARTITION OF documents FOR VALUES WITH (MODULUS 8, REMAINDER 3);
CREATE TABLE documents_p4 PARTITION OF documents FOR VALUES WITH (MODULUS 8, REMAINDER 4);
CREATE TABLE documents_p5 PARTITION OF documents FOR VALUES WITH (MODULUS 8, REMAINDER 5);
CREATE TABLE documents_p6 PARTITION OF documents FOR VALUES WITH (MODULUS 8, REMAINDER 6);
CREATE TABLE documents_p7 PARTITION OF documents FOR VALUES WITH (MODULUS 8, REMAINDER 7);

-- CREATE INDEX on a partitioned table's parent automatically creates and
-- attaches a matching local index on every existing (and future) partition.
CREATE INDEX idx_documents_tenant ON documents (tenant_id);
CREATE INDEX idx_documents_tenant_status ON documents (tenant_id, status);
CREATE INDEX idx_documents_updated_at ON documents (tenant_id, updated_at);

-- document_id is NOT a DB-enforced foreign key -- see the comment on the
-- `documents` table above for why (partitioned-table FK requires carrying
-- tenant_id into every child row; skipped since hard deletes never happen).
CREATE TABLE document_tags (
    document_id UUID NOT NULL,
    tag         VARCHAR(255) NOT NULL
);

CREATE INDEX idx_document_tags_document ON document_tags (document_id);

-- Per-document ACL entries. Independently queried from tags (see
-- ARCHITECTURE.md "Nested field" section for why this is mapped `nested`
-- in Elasticsearch rather than as plain arrays).
CREATE TABLE document_permissions (
    document_id  UUID NOT NULL,
    principal_id VARCHAR(255) NOT NULL,
    role         VARCHAR(32) NOT NULL
);

CREATE INDEX idx_document_permissions_document ON document_permissions (document_id);

-- Transactional outbox: written in the same DB transaction as the document
-- mutation it describes, so "the write happened" and "an event will be
-- published for it" are atomic — closing the dual-write gap that a
-- direct-to-Kafka publish has (Postgres commits, Kafka publish fails,
-- document silently never gets indexed). OutboxRelay polls this table and
-- publishes to Kafka, deleting each row only after a successful send; a
-- crash between "sent" and "deleted" just means an at-most-once-affected
-- row gets republished, which is harmless because indexer-worker's writes
-- are idempotent upserts by document id.
CREATE TABLE document_outbox (
    id          UUID PRIMARY KEY,
    document_id UUID NOT NULL,
    tenant_id   VARCHAR(64) NOT NULL,
    action_type VARCHAR(32) NOT NULL,
    occurred_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX idx_document_outbox_created_at ON document_outbox (created_at);

-- Seed a couple of demo tenants so the API is usable out of the box.
INSERT INTO tenants (tenant_id, name, rate_limit_per_second) VALUES
    ('acme', 'Acme Corp', 20),
    ('globex', 'Globex Inc', 20);
