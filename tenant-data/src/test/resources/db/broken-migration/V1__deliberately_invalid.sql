-- Deliberately invalid SQL, used by TenantSchemaInitializerTest to make Flyway fail.
-- A migration that cannot run is the only reliable way to exercise the failure path: pointing
-- Flyway at a location that does not exist is not an error, it simply finds no migrations.
THIS IS NOT VALID SQL;
