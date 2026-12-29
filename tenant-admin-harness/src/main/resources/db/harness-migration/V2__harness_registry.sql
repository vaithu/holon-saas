-- The harness's own platform-schema tables: the tenant registry an application owns.
--
-- Numbered V2 because the framework reserves V1 (and V1.x) for its own scripts. Under the SHARED
-- strategy the harness runs the framework's tenant-schema scripts (db/tenant-migration,
-- V1 ... V1.6) through its own Flyway configuration, and two scripts with the same version in one
-- history make Flyway refuse to start ("Found more than one migration with version 1"). An
-- application numbers its own platform-schema scripts V2__ and higher for the same reason.
--
-- Everything else in this schema comes from the framework's own scripts: db/tenant-migration through
-- this application's Flyway, and db/platform-migration through the framework's own
-- PlatformSchemaInitializer, which keeps a separate history table and must not be listed in
-- spring.flyway.locations. That second run also creates the operator tables (audit, billing,
-- quota), which the tenant-schema scripts no longer create. This file therefore holds only what an
-- application has to write itself.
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
