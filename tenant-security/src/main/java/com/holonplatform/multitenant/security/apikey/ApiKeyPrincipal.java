package com.holonplatform.multitenant.security.apikey;

import com.holonplatform.multitenant.PermissionBearingPrincipal;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.security.TenantAwareUserDetails;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Authenticated principal for a machine request authenticated by an API key.
 *
 * <p>It implements {@link TenantAwareUserDetails} so the existing tenant isolation filter and
 * principal-based tenant resolution work unchanged. The granted authorities are exactly the key's
 * configured permission scopes — no role authorities are synthesised.
 *
 * <p>It also implements {@link PermissionBearingPrincipal}: a service principal has no
 * {@code tenant_users} membership, so permission checks must authorize it from these scopes
 * rather than from a tenant role.
 */
public final class ApiKeyPrincipal implements TenantAwareUserDetails, PermissionBearingPrincipal {

    private static final long serialVersionUID = 1L;

    private final String username;
    private final TenantDetails tenantDetails;
    private final String keyPrefix;
    private final String serviceAccount;
    private final String keyName;
    private final Set<String> scopes;
    private final List<GrantedAuthority> authorities;

    public ApiKeyPrincipal(TenantApiKey apiKey, TenantDetails tenantDetails) {
        Objects.requireNonNull(apiKey, "apiKey must not be null");
        this.tenantDetails = Objects.requireNonNull(tenantDetails, "tenantDetails must not be null");
        this.keyPrefix = apiKey.getPrefix();
        this.serviceAccount = apiKey.getServiceAccount();
        this.keyName = apiKey.getName();
        this.scopes = Collections.unmodifiableSet(new LinkedHashSet<>(apiKey.scopeSet()));
        String principalName = (serviceAccount != null && !serviceAccount.isBlank())
                ? serviceAccount
                : apiKey.getPrefix();
        this.username = "service:" + principalName;
        List<GrantedAuthority> granted = new ArrayList<>();
        for (String scope : this.scopes) {
            granted.add(new SimpleGrantedAuthority(scope));
        }
        this.authorities = Collections.unmodifiableList(granted);
    }

    @Override public String getUsername() { return username; }
    @Override public String getPassword() { return ""; }
    @Override public Collection<? extends GrantedAuthority> getAuthorities() { return authorities; }
    @Override public boolean isAccountNonExpired() { return true; }
    @Override public boolean isAccountNonLocked() { return true; }
    @Override public boolean isCredentialsNonExpired() { return true; }
    @Override public boolean isEnabled() { return true; }

    @Override public String getTenantId() { return tenantDetails.tenantId(); }
    @Override public TenantDetails getTenantDetails() { return tenantDetails; }

    public String getKeyPrefix() { return keyPrefix; }

    public String getServiceAccount() { return serviceAccount; }

    public String getKeyName() { return keyName; }

    public Set<String> getScopes() { return scopes; }

    /**
     * Returns the key's configured scopes as directly granted permissions.
     */
    @Override
    public Set<String> grantedPermissions() {
        return scopes;
    }
}
