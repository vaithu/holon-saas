package com.holonplatform.multitenant.mail;

import com.holonplatform.mail.processor.MailProcessingReport;
import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantStatus;
import com.holonplatform.multitenant.mail.config.TenantMailProperties;
import com.holonplatform.multitenant.mail.internal.DefaultTenantMailService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Behaviour of the multi-tenant bridge. The assertions that matter are the ones about tenant
 * context: a background poller that loses the context does not fail, it writes into the wrong
 * schema, so these tests record the context observed at the moment each mailbox is polled.
 */
class DefaultTenantMailServiceTest {

    private final TenantMailProperties properties = new TenantMailProperties();

    @AfterEach
    void clearContext() {
        TenantContext.clear();
    }

    private static TenantDetails tenant(String id) {
        return TenantDetails.builder(id).name(id).status(TenantStatus.ACTIVE).build();
    }

    private TenantMailService service(List<TenantDetails> tenants,
                                      TenantMailAccountResolver resolver,
                                      TenantMailProviderFactory factory) {
        return new DefaultTenantMailService(() -> tenants, resolver, factory, List.of(), null, null, properties);
    }

    @Test
    @DisplayName("each tenant's mailbox is polled with that tenant's context bound")
    void pollsEachTenantInItsOwnContext() {
        final List<String> observed = new ArrayList<>();
        final List<TenantDetails> tenants = List.of(tenant("acme"), tenant("globex"), tenant("initech"));

        final TenantMailService service = service(tenants,
                t -> Optional.of(TenantMailAccount.of(t.tenantId() + "@example.test", null)),
                (t, a) -> new RecordingMailProvider(a.accountId(),
                        () -> observed.add(TenantContext.require().tenantId())));

        final List<MailProcessingReport> reports = service.pollAll();

        assertEquals(List.of("acme", "globex", "initech"), observed);
        assertEquals(3, reports.size());
        // The context must not leak out of the cycle.
        assertFalse(TenantContext.isSet());
    }

    @Test
    @DisplayName("a tenant with no mailbox configured is skipped without failing")
    void tenantWithoutMailboxIsSkipped() {
        final List<TenantDetails> tenants = List.of(tenant("acme"), tenant("globex"));

        final TenantMailService service = service(tenants,
                t -> "acme".equals(t.tenantId())
                        ? Optional.of(TenantMailAccount.of("acme@example.test", null))
                        : Optional.empty(),
                (t, a) -> new RecordingMailProvider(a.accountId(), () -> {
                }));

        assertEquals(1, service.pollAll().size());
        assertTrue(service.poll(tenant("globex")).isEmpty());
    }

    @Test
    @DisplayName("one failing tenant does not stop the others from being polled")
    void failureIsIsolatedToOneTenant() {
        final List<String> polled = new ArrayList<>();
        final List<TenantDetails> tenants = List.of(tenant("acme"), tenant("broken"), tenant("initech"));

        final TenantMailService service = service(tenants,
                t -> Optional.of(TenantMailAccount.of(t.tenantId() + "@example.test", null)),
                (t, a) -> new RecordingMailProvider(a.accountId(), () -> {
                    if ("broken".equals(TenantContext.require().tenantId())) {
                        throw new IllegalStateException("mailbox unreachable");
                    }
                    polled.add(TenantContext.require().tenantId());
                }));

        final List<MailProcessingReport> reports = service.pollAll();

        assertEquals(List.of("acme", "initech"), polled);
        assertEquals(2, reports.size(), "the failing tenant is omitted from the reports");
    }

    @Test
    @DisplayName("the processor of a tenant is built once and reused across cycles")
    void processorIsCachedPerTenant() {
        final AtomicInteger built = new AtomicInteger();
        final List<TenantDetails> tenants = List.of(tenant("acme"), tenant("globex"));

        final TenantMailService service = service(tenants,
                t -> Optional.of(TenantMailAccount.of(t.tenantId() + "@example.test", null)),
                (t, a) -> {
                    built.incrementAndGet();
                    return new RecordingMailProvider(a.accountId(), () -> {
                    });
                });

        service.pollAll();
        service.pollAll();
        service.pollAll();

        assertEquals(2, built.get(), "one provider per tenant, not one per cycle");
    }

    @Test
    @DisplayName("changing a tenant's mailbox configuration rebuilds its processor")
    void configurationChangeRebuildsProcessor() {
        final AtomicInteger built = new AtomicInteger();
        final List<String> mailboxes = new ArrayList<>();
        final TenantDetails acme = tenant("acme");
        final String[] mailbox = {"old@example.test"};

        final TenantMailService service = service(List.of(acme),
                t -> Optional.of(TenantMailAccount.of(mailbox[0], null)),
                (t, a) -> {
                    built.incrementAndGet();
                    mailboxes.add(a.accountId());
                    return new RecordingMailProvider(a.accountId(), () -> {
                    });
                });

        service.pollAll();
        service.pollAll();
        assertEquals(1, built.get());

        mailbox[0] = "new@example.test";
        service.pollAll();

        assertEquals(2, built.get());
        assertEquals(List.of("old@example.test", "new@example.test"), mailboxes);
    }

    @Test
    @DisplayName("a failing poll evicts the tenant so the next cycle rebuilds its client")
    void failureEvictsCachedProcessor() {
        final AtomicInteger built = new AtomicInteger();
        final TenantDetails acme = tenant("acme");

        final TenantMailService service = service(List.of(acme),
                t -> Optional.of(TenantMailAccount.of("acme@example.test", null)),
                (t, a) -> {
                    built.incrementAndGet();
                    return new RecordingMailProvider(a.accountId(), () -> {
                        throw new IllegalStateException("credential revoked");
                    });
                });

        assertThrows(IllegalStateException.class, () -> service.poll(acme));
        assertThrows(IllegalStateException.class, () -> service.poll(acme));

        assertEquals(2, built.get(), "the stale client is discarded rather than retried");
    }

    @Test
    @DisplayName("the cache is bounded and evicts the least recently used tenant")
    void cacheIsBounded() {
        properties.setProcessorCacheSize(2);
        final AtomicInteger built = new AtomicInteger();
        final List<TenantDetails> tenants = List.of(tenant("a"), tenant("b"), tenant("c"));

        final TenantMailService service = service(tenants,
                t -> Optional.of(TenantMailAccount.of(t.tenantId() + "@example.test", null)),
                (t, a) -> {
                    built.incrementAndGet();
                    return new RecordingMailProvider(a.accountId(), () -> {
                    });
                });

        service.pollAll();
        assertEquals(3, built.get());
        // With capacity 2 and three tenants, every cycle evicts and rebuilds.
        service.pollAll();
        assertEquals(6, built.get());
    }

    @Test
    @DisplayName("max tenants per cycle bounds how much work one cycle does")
    void maxTenantsPerCycleIsHonoured() {
        properties.setMaxTenantsPerCycle(2);
        final List<TenantDetails> tenants = List.of(tenant("a"), tenant("b"), tenant("c"));

        final TenantMailService service = service(tenants,
                t -> Optional.of(TenantMailAccount.of(t.tenantId() + "@example.test", null)),
                (t, a) -> new RecordingMailProvider(a.accountId(), () -> {
                }));

        assertEquals(2, service.pollAll().size());
    }

    @Test
    @DisplayName("customizers see the tenant their processor is being built for")
    void customizersReceiveTheTenant() {
        final List<String> seen = new ArrayList<>();
        final TenantMailProcessorCustomizer customizer =
                (t, a, b) -> seen.add(t.tenantId() + ":" + a.accountId());

        final TenantMailService service = new DefaultTenantMailService(
                () -> List.of(tenant("acme")),
                t -> Optional.of(TenantMailAccount.of("acme@example.test", null)),
                (t, a) -> new RecordingMailProvider(a.accountId(), () -> {
                }),
                List.of(customizer), null, null, properties);

        service.pollAll();

        assertEquals(List.of("acme:acme@example.test"), seen);
    }

    @Test
    @DisplayName("a tenant locked by another node is skipped, and its lease is released afterwards")
    void lockedTenantsAreSkippedAndLeasesReleased() {
        final List<String> polled = new ArrayList<>();
        final List<String> released = new ArrayList<>();
        final List<TenantDetails> tenants = List.of(tenant("acme"), tenant("globex"), tenant("initech"));

        // Stands in for another node already polling 'globex'.
        final TenantMailLock lock = (tenantId, lease) -> {
            if ("globex".equals(tenantId)) {
                return Optional.empty();
            }
            return Optional.of(new TenantMailLock.Lease() {

                @Override
                public String tenantId() {
                    return tenantId;
                }

                @Override
                public void close() {
                    released.add(tenantId);
                }
            });
        };

        final TenantMailService service = new DefaultTenantMailService(
                () -> tenants,
                t -> Optional.of(TenantMailAccount.of(t.tenantId() + "@example.test", null)),
                (t, a) -> new RecordingMailProvider(a.accountId(),
                        () -> polled.add(TenantContext.require().tenantId())),
                List.of(), null, lock, properties);

        final List<MailProcessingReport> reports = service.pollAll();

        assertEquals(List.of("acme", "initech"), polled, "the locked mailbox is left to the other node");
        assertEquals(List.of("acme", "initech"), released, "every lease taken is handed back");
        assertEquals(2, reports.size());
    }

    @Test
    @DisplayName("the lease is released even when polling the mailbox fails")
    void leaseIsReleasedOnFailure() {
        final List<String> released = new ArrayList<>();
        final TenantDetails acme = tenant("acme");

        final TenantMailLock lock = (tenantId, lease) -> Optional.of(new TenantMailLock.Lease() {

            @Override
            public String tenantId() {
                return tenantId;
            }

            @Override
            public void close() {
                released.add(tenantId);
            }
        });

        final TenantMailService service = new DefaultTenantMailService(
                () -> List.of(acme),
                t -> Optional.of(TenantMailAccount.of("acme@example.test", null)),
                (t, a) -> new RecordingMailProvider(a.accountId(), () -> {
                    throw new IllegalStateException("mailbox unreachable");
                }),
                List.of(), null, lock, properties);

        assertThrows(IllegalStateException.class, () -> service.poll(acme));

        assertEquals(List.of("acme"), released, "a failed poll must not strand the lease");
    }

    @Test
    @DisplayName("the lease is taken and released with no tenant bound, so it uses the platform schema")
    void leaseIsAcquiredOutsideTenantContext() {
        final List<String> contextAtAcquire = new ArrayList<>();
        final List<String> contextAtRelease = new ArrayList<>();

        final TenantMailLock lock = (tenantId, lease) -> {
            contextAtAcquire.add(String.valueOf(TenantContext.peekTenantId()));
            return Optional.of(new TenantMailLock.Lease() {

                @Override
                public String tenantId() {
                    return tenantId;
                }

                @Override
                public void close() {
                    contextAtRelease.add(String.valueOf(TenantContext.peekTenantId()));
                }
            });
        };

        final TenantMailService service = new DefaultTenantMailService(
                () -> List.of(tenant("acme")),
                t -> Optional.of(TenantMailAccount.of("acme@example.test", null)),
                (t, a) -> new RecordingMailProvider(a.accountId(), () -> {
                }),
                List.of(), null, lock, properties);

        // Simulate a manual poll triggered from a thread that already has a tenant bound.
        TenantContext.set(tenant("someone-else"));
        service.poll(tenant("acme"));

        assertEquals(List.of("null"), contextAtAcquire, "the lease must not be written to a tenant schema");
        assertEquals(List.of("null"), contextAtRelease);
        assertEquals("someone-else", TenantContext.peekTenantId(), "the caller's context is restored");
    }

    @Test
    @DisplayName("evicting an unknown tenant is a no-op")
    void evictUnknownTenantIsSafe() {
        final TenantMailService service = service(List.of(),
                TenantMailAccountResolver.none(), (t, a) -> {
                    throw new AssertionError("should not be called");
                });

        service.evict("nobody");
        service.evictAll();
    }

    @Test
    @DisplayName("a resolver falls back to the next one when it has no answer")
    void resolverFallbackChains() {
        final TenantMailAccount fallback = TenantMailAccount.of("shared@example.test", null);
        final TenantMailAccountResolver chain = TenantMailAccountResolver.none()
                .orElse(t -> Optional.of(fallback));

        assertSame(fallback, chain.resolve(tenant("acme")).orElseThrow());
    }

    @Test
    @DisplayName("the shared resolver tags each account with its tenant")
    void sharedResolverTagsTenant() {
        properties.getShared().setAccountId("ops@example.test");
        final TenantMailAccountResolver resolver =
                new com.holonplatform.multitenant.mail.internal.SharedTenantMailAccountResolver(
                        properties.getShared());

        final TenantMailAccount account = resolver.resolve(tenant("acme")).orElseThrow();

        assertEquals("ops@example.test", account.accountId());
        assertEquals("acme", account.attribute("tenantId").orElseThrow());
    }

    @Test
    @DisplayName("an unconfigured shared mailbox resolves nothing rather than failing")
    void sharedResolverWithoutConfigurationResolvesNothing() {
        final TenantMailAccountResolver resolver =
                new com.holonplatform.multitenant.mail.internal.SharedTenantMailAccountResolver(
                        properties.getShared());

        assertTrue(resolver.resolve(tenant("acme")).isEmpty());
    }

    @Test
    @DisplayName("credentials are never exposed through toString")
    void accountToStringIsRedacted() {
        final TenantMailAccount account = new TenantMailAccount(
                "ops@example.test", "file:/etc/secrets/key.json", null, Map.of());

        assertFalse(account.toString().contains("key.json"));
    }
}
