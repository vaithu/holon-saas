-- Platform ("control plane") schema of the tenant administration harness.
--
-- The same three tables saas-demo's platform migration creates, in H2's default PUBLIC schema.
-- The framework ships no migration for this schema: tenant-onboarding's db/tenant-migration scripts
-- belong to each tenant's own schema, and the harness runs in shared-schema mode (no tenant-data
-- module, so no TenantSchemaInitializer), where provisioning writes the registry row only.
--
-- Column names and types mirror com.holonplatform.multitenant.TenantDetails exactly, because the
-- registry is read and written through JPA with no tenant bound to the TenantContext.

CREATE TABLE IF NOT EXISTS tenant (
    tenant_id VARCHAR(64)  NOT NULL PRIMARY KEY,
    name      VARCHAR(255),
    plan      VARCHAR(32)  NOT NULL,
    status    VARCHAR(32)  NOT NULL,
    locale    VARCHAR(32),
    timezone  VARCHAR(64),
    theme     VARCHAR(64)
);

CREATE TABLE IF NOT EXISTS tenant_features (
    tenant_id   VARCHAR(64)  NOT NULL REFERENCES tenant (tenant_id),
    feature_key VARCHAR(100) NOT NULL,
    PRIMARY KEY (tenant_id, feature_key)
);

-- Also where tenant-admin keeps the offboarding record: the lifecycle snapshot is attribute-backed
-- on the tenant entity, so the console reads it through the same table.
CREATE TABLE IF NOT EXISTS tenant_attributes (
    tenant_id  VARCHAR(64)  NOT NULL REFERENCES tenant (tenant_id),
    attr_key   VARCHAR(255) NOT NULL,
    attr_value TEXT,
    PRIMARY KEY (tenant_id, attr_key)
);
