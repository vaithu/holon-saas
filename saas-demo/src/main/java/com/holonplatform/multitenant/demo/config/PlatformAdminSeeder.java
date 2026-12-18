package com.holonplatform.multitenant.demo.config;

import java.util.Objects;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

import com.holonplatform.multitenant.demo.account.PlatformAccountStore;

/**
 * Creates the platform operator account on start-up.
 *
 * <p>Seeding happens in Java rather than in the Flyway migration because the password has to be
 * run through the application's {@link PasswordEncoder}; a hard-coded BCrypt hash in SQL would
 * silently stop working the moment the encoder is changed.
 *
 * <p>The row is written through {@link PlatformAccountStore}, which persists it through JPA in
 * platform scope (the {@code demo_account} table lives in the default schema) and is keyed on the
 * reserved {@link PlatformAdmin#WORKSPACE} pseudo-workspace so it shares the table with real
 * tenant members without colliding with any of them.
 */
@Component
public class PlatformAdminSeeder implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(PlatformAdminSeeder.class);

    private final PlatformAccountStore accountStore;
    private final PasswordEncoder     passwordEncoder;

    public PlatformAdminSeeder(PlatformAccountStore accountStore, PasswordEncoder passwordEncoder) {
        this.accountStore    = Objects.requireNonNull(accountStore, "accountStore must not be null");
        this.passwordEncoder = Objects.requireNonNull(passwordEncoder, "passwordEncoder must not be null");
    }

    @Override
    public void run(ApplicationArguments args) {
        accountStore.save(PlatformAdmin.WORKSPACE, PlatformAdmin.EMAIL,
                passwordEncoder.encode(PlatformAdmin.PASSWORD));
        log.info("Platform operator seeded: workspace '{}', email '{}'",
                PlatformAdmin.WORKSPACE, PlatformAdmin.EMAIL);
    }
}
