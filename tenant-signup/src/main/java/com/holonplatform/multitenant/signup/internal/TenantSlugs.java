package com.holonplatform.multitenant.signup.internal;

import com.holonplatform.multitenant.TenantIdentifiers;

import java.util.Locale;
import java.util.UUID;

/**
 * Internal slug-generation helper shared by {@code SignupService}.
 *
 * <p>Delegates validation to {@link TenantIdentifiers} so a generated slug always satisfies
 * the canonical tenant-identifier rules (3-64 characters, lowercase letters/digits/hyphens,
 * no leading or trailing hyphen) — instead of duplicating that pattern here and drifting.
 */
public final class TenantSlugs {

    private static final int MAX_LENGTH = 64;

    private TenantSlugs() {
    }

    public static String slugify(String companyName) {
        String source = companyName != null ? companyName : "";
        String slug = source.toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9]+", "-")
                .replaceAll("^-+|-+$", "");

        if (slug.length() > MAX_LENGTH) {
            slug = slug.substring(0, MAX_LENGTH).replaceAll("-+$", "");
        }

        if (!TenantIdentifiers.isValid(slug)) {
            // Too short (or empty) — append a random alphanumeric suffix while respecting the
            // canonical rules: never start with a hyphen and never exceed 64 characters.
            String suffix = "ws" + Math.abs(UUID.randomUUID().hashCode() % 1_000_000);
            int maxBase = MAX_LENGTH - suffix.length() - 1;
            String base = slug;
            if (base.length() > maxBase) {
                base = base.substring(0, Math.max(0, maxBase)).replaceAll("-+$", "");
            }
            slug = base.isEmpty() ? suffix : base + "-" + suffix;
        }

        if (!TenantIdentifiers.isValid(slug)) {
            // Extremely defensive fallback (e.g. a name made entirely of separators).
            slug = "ws" + Math.abs(UUID.randomUUID().hashCode() % 1_000_000_000);
        }
        return TenantIdentifiers.requireValid(slug);
    }
}
