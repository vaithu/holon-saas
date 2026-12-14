package com.holonplatform.multitenant.mail.internal;

import com.holonplatform.multitenant.mail.TenantMailService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Drives {@link TenantMailService#pollAll()} on a fixed delay.
 *
 * <p>Two properties of this class matter more than its size. It never lets an exception escape the
 * scheduled method, because Spring's scheduler silently cancels a task whose method throws — one
 * bad cycle would otherwise stop mailbox automation for the whole deployment until restart. And it
 * refuses to start a cycle while the previous one is still running, so a deployment whose cycle
 * occasionally runs longer than the poll interval degrades into back-to-back cycles instead of
 * accumulating overlapping ones.
 *
 * <p>Note that the guard is per node. On its own it does nothing about two <em>nodes</em> polling
 * the same tenant at the same time — that is what {@code TenantMailLock} is for, and it is enabled
 * with {@code holon.tenant.mail.lock.enabled=true}.
 */
public class TenantMailPoller {

    private static final Logger LOGGER = LoggerFactory.getLogger(TenantMailPoller.class);

    private final TenantMailService service;
    private final AtomicBoolean running = new AtomicBoolean(false);

    /**
     * @param service the service to drive (not null)
     */
    public TenantMailPoller(TenantMailService service) {
        this.service = Objects.requireNonNull(service, "service must not be null");
    }

    /**
     * Runs one polling cycle across all selected tenants.
     *
     * <p>Scheduled by the module auto-configuration; also safe to call directly.
     */
    @Scheduled(
            fixedDelayString = "${holon.tenant.mail.poll-interval:5m}",
            initialDelayString = "${holon.tenant.mail.initial-delay:1m}")
    public void poll() {
        if (!running.compareAndSet(false, true)) {
            LOGGER.debug("Previous mailbox polling cycle is still running, skipping this one");
            return;
        }
        try {
            final long started = System.nanoTime();
            final int polled = service.pollAll().size();
            LOGGER.debug("Mailbox polling cycle finished: {} tenant(s) polled in {} ms",
                    polled, (System.nanoTime() - started) / 1_000_000L);
        } catch (RuntimeException e) {
            // Must not propagate: a throwing scheduled method is cancelled and never runs again.
            LOGGER.error("Mailbox polling cycle failed: {}", e.getMessage(), e);
        } finally {
            running.set(false);
        }
    }
}
