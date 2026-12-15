package com.holonplatform.multitenant.signup.password;

import org.springframework.context.ApplicationEvent;

import java.util.Objects;

/**
 * Published after a tenant user's password has been changed, either through a reset token
 * ({@link PasswordResetService#confirmReset}) or by the user themselves
 * ({@link PasswordResetService#changePassword}).
 *
 * <h2>Why an event and not a direct call</h2>
 * <p>Session revocation lives in {@code tenant-security} ({@code TenantSessionRevocationHooks}),
 * which this module does not depend on. Publishing an event lets the starter — or any
 * application — revoke the user's live sessions after a password change without creating a
 * module dependency in either direction. A password change that leaves old sessions alive
 * defeats the purpose of changing the password after a suspected compromise, so the framework
 * ships that wiring in the starter rather than leaving it as an exercise.
 *
 * <p>The event carries the email rather than a user id because credentials are keyed by
 * (tenant, email) in the application-owned platform store.
 */
public class PasswordChangedEvent extends ApplicationEvent {

    private static final long serialVersionUID = 1L;

    private final String tenantId;
    private final String email;

    public PasswordChangedEvent(Object source, String tenantId, String email) {
        super(source);
        this.tenantId = Objects.requireNonNull(tenantId, "tenantId must not be null");
        this.email = Objects.requireNonNull(email, "email must not be null");
    }

    public String getTenantId() {
        return tenantId;
    }

    /** Normalised (trimmed, lower-cased) email of the account whose password changed. */
    public String getEmail() {
        return email;
    }

}
