-- Cross-node mailbox polling lease for holon-multi-tenant-mail.
--
-- This table belongs in the PLATFORM schema, not in a tenant schema: it coordinates polling
-- across tenants and must be visible to every node.
--
-- A row is a lease, not a permanent lock. 'expires_at' is what makes the scheme safe against a
-- node that crashes mid-poll: the lease lapses on its own and another node takes over, rather
-- than the tenant's mail going unprocessed until an operator clears a stuck row.

CREATE TABLE tenant_mail_lock (
    tenant_id   VARCHAR(128) NOT NULL,
    owner       VARCHAR(200) NOT NULL,
    acquired_at TIMESTAMP    NOT NULL,
    expires_at  TIMESTAMP    NOT NULL,
    CONSTRAINT pk_tenant_mail_lock PRIMARY KEY (tenant_id)
);

-- The primary key does the real work: it is what makes two nodes inserting the same tenant
-- concurrently resolve to exactly one winner. This index only supports operational queries such as
-- "which leases are stale?".
CREATE INDEX idx_tenant_mail_lock_expires ON tenant_mail_lock (expires_at);
