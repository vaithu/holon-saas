-- A stand-in for the framework's tenant scripts, used by SharedSchemaInitializerTest: the
-- mechanics under test are Flyway's (history table, baseline, idempotency), not the scripts.
CREATE TABLE IF NOT EXISTS shared_test_table (
    id VARCHAR(64) NOT NULL PRIMARY KEY
);