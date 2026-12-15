package com.holonplatform.multitenant.audit;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.*;

/**
 * Tests for the write-once semantics of {@link AuditEntry}.
 *
 * <p>The setters must stay public and JavaBean-shaped so Holon's {@code BeanDatastore} can map
 * a bean onto a freshly constructed JPA entity, so immutability is enforced by the JPA lifecycle
 * callbacks ({@code @PostLoad} / {@code @PostPersist}) instead of by removing the setters. These
 * tests drive those callbacks directly.
 */
class AuditEntryImmutabilityTest {

    private static AuditEntry newEntry() {
        return AuditEntry.builder("acme", AuditAction.UPDATE)
                .actor("alice")
                .resourceType("User")
                .resourceId("u-1")
                .description("changed role")
                .severity(AuditSeverity.WARNING)
                .ipAddress("203.0.113.7")
                .build();
    }

    @Test
    @DisplayName("a freshly built entry is writable (Holon maps beans onto new entities via setters)")
    void freshEntryIsWritable() {
        AuditEntry entry = new AuditEntry();

        assertThatCode(() -> {
            entry.setId(1L);
            entry.setTenantId("acme");
            entry.setAction(AuditAction.UPDATE);
            entry.setActor("alice");
            entry.setResourceType("User");
            entry.setResourceId("u-1");
            entry.setDescription("changed role");
            entry.setIpAddress("203.0.113.7");
            entry.setSeverity(AuditSeverity.WARNING);
            entry.setCreatedAt(java.time.Instant.now());
        }).doesNotThrowAnyException();

        assertThat(entry.getTenantId()).isEqualTo("acme");
    }

    @Test
    @DisplayName("a loaded entry refuses every setter")
    void loadedEntryIsImmutable() {
        AuditEntry entry = newEntry();
        entry.setId(42L);
        entry.markImmutable(); // what @PostLoad does

        assertThatThrownBy(() -> entry.setTenantId("other")).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> entry.setAction(AuditAction.DELETE)).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> entry.setActor("mallory")).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> entry.setResourceType("Tenant")).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> entry.setResourceId("x")).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> entry.setDescription("rewritten")).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> entry.setIpAddress("198.51.100.1")).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> entry.setSeverity(AuditSeverity.INFO)).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> entry.setCreatedAt(java.time.Instant.EPOCH)).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> entry.setId(7L)).isInstanceOf(UnsupportedOperationException.class);

        // ...and the values are untouched
        assertThat(entry.getTenantId()).isEqualTo("acme");
        assertThat(entry.getActor()).isEqualTo("alice");
        assertThat(entry.getSeverity()).isEqualTo(AuditSeverity.WARNING);
    }

    @Test
    @DisplayName("a persisted entry refuses every setter")
    void persistedEntryIsImmutable() {
        AuditEntry entry = newEntry();
        entry.markImmutable(); // what @PostPersist does

        assertThatThrownBy(() -> entry.setActor("mallory")).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    @DisplayName("JPA @PreUpdate callback refuses to update an audit row")
    void preUpdateIsRefused() {
        AuditEntry entry = newEntry();

        assertThatThrownBy(entry::refuseUpdate)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("immutable");
    }

    @Test
    @DisplayName("JPA @PreRemove callback refuses to delete a single audit row")
    void preRemoveIsRefused() {
        AuditEntry entry = newEntry();

        assertThatThrownBy(entry::refuseRemove)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("deleteAll");
    }

    @Test
    @DisplayName("the entity declares an index on (tenant_id, severity)")
    void declaresTenantSeverityIndex() {
        jakarta.persistence.Table table = AuditEntry.class.getAnnotation(jakarta.persistence.Table.class);

        assertThat(table).isNotNull();
        assertThat(table.indexes())
                .extracting(jakarta.persistence.Index::columnList)
                .contains("tenant_id, severity");
    }
}
