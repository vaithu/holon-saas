package com.holonplatform.multitenant.demo.account;

import java.io.Serializable;
import java.util.Objects;

/**
 * Composite primary key of {@code demo_account}: the same person may hold an account in more than
 * one workspace, which is why the login form asks for the workspace as well as the email.
 */
public class PlatformAccountId implements Serializable {

    private static final long serialVersionUID = 1L;

    private String tenantId;
    private String email;

    /** Required by JPA. */
    public PlatformAccountId() {
    }

    public PlatformAccountId(String tenantId, String email) {
        this.tenantId = tenantId;
        this.email = email;
    }

    public String getTenantId() {
        return tenantId;
    }

    public void setTenantId(String tenantId) {
        this.tenantId = tenantId;
    }

    public String getEmail() {
        return email;
    }

    public void setEmail(String email) {
        this.email = email;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof PlatformAccountId that)) {
            return false;
        }
        return Objects.equals(tenantId, that.tenantId) && Objects.equals(email, that.email);
    }

    @Override
    public int hashCode() {
        return Objects.hash(tenantId, email);
    }
}
