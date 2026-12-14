-- ============================================================
-- V1.2__tenant_mail_tables.sql
--
-- Framework-level table for the optional tenant-mail module, created in
-- every tenant schema by the automatic onboarding process.
--
-- Separate from V1.1 rather than appended to it: V1.1 has already been
-- applied in existing deployments, and editing an applied migration
-- changes its checksum, which makes Flyway refuse to start. A new script
-- is the only safe way to add a table after the fact.
--
-- Still inside the framework's reserved "V1.x" band, so it sorts after
-- the baseline and before any V2+ script a consuming application owns.
--
-- Mirrors META-INF/holon-mail/schema.sql from holon-mail-core, which is
-- the authoritative definition; the types here are the H2/PostgreSQL
-- portable subset. The column names are NOT adjustable — they are fixed
-- by DatastoreProcessedMessageStore, which addresses them by name.
--
-- Note the composite primary key: it is what makes the pipeline safe to
-- poll from several nodes. A duplicate insert fails outright instead of
-- producing a second activity record for the same message.
-- ============================================================

-- â”€â”€ tenant-mail â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€â”€
-- Mirrors com.holonplatform.mail.store.DatastoreProcessedMessageStore
CREATE TABLE IF NOT EXISTS mail_activity (
    account_id   VARCHAR(320)     NOT NULL,
    message_id   VARCHAR(255)     NOT NULL,
    thread_id    VARCHAR(255),
    subject      VARCHAR(500),
    sender       VARCHAR(320),
    received_at  TIMESTAMP,
    category     VARCHAR(64)      NOT NULL,
    confidence   DOUBLE PRECISION NOT NULL,
    route_name   VARCHAR(255),
    status       VARCHAR(16)      NOT NULL,
    action       VARCHAR(500),
    attempts     INTEGER          NOT NULL,
    processed_at TIMESTAMP        NOT NULL,
    reference    VARCHAR(255),
    detail       VARCHAR(1000),
    CONSTRAINT pk_mail_activity PRIMARY KEY (account_id, message_id)
);

-- Backs the owner's "most recent activity" screen.
CREATE INDEX IF NOT EXISTS ix_mail_activity_processed_at
    ON mail_activity (account_id, processed_at DESC);

-- Backs filtering the activity log by what the message was recognised as.
CREATE INDEX IF NOT EXISTS ix_mail_activity_category
    ON mail_activity (account_id, category);
