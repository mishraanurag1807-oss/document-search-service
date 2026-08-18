CREATE TABLE tenants (
    tenant_id             VARCHAR(64) PRIMARY KEY,
    name                  VARCHAR(255) NOT NULL,
    active                BOOLEAN NOT NULL DEFAULT TRUE,
    rate_limit_per_second INTEGER NOT NULL DEFAULT 20,
    created_at            TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE documents (
    id          UUID PRIMARY KEY,
    tenant_id   VARCHAR(64) NOT NULL REFERENCES tenants (tenant_id),
    title       VARCHAR(1024) NOT NULL,
    content     TEXT NOT NULL,
    status      VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX idx_documents_tenant ON documents (tenant_id);
CREATE INDEX idx_documents_tenant_status ON documents (tenant_id, status);

CREATE TABLE document_tags (
    document_id UUID NOT NULL REFERENCES documents (id) ON DELETE CASCADE,
    tag         VARCHAR(255) NOT NULL
);

CREATE INDEX idx_document_tags_document ON document_tags (document_id);

-- Seed a couple of demo tenants so the API is usable out of the box.
INSERT INTO tenants (tenant_id, name, rate_limit_per_second) VALUES
    ('acme', 'Acme Corp', 20),
    ('globex', 'Globex Inc', 20);
