package com.holonplatform.multitenant.permissions;

import java.util.Objects;
import java.util.function.Supplier;

/**
 * Explicit marker for legitimate system / bootstrap operations that must be allowed to call
 * permission-guarded service methods without an authenticated tenant user — for example
 * permission seeding when a workspace is provisioned.
 *
 * <p>This is deliberately <strong>not</strong> implemented as "no authentication present": an
 * unauthenticated request must still be denied by {@code @RequiresPermission}. Only code that
 * explicitly enters a system scope through {@link #runAsSystem(Runnable)} or
 * {@link #callAsSystem(Supplier)} bypasses the permission guard, and the marker is removed as
 * soon as that block exits. Nesting is supported and restores the previous state.
 *
 * <p>The marker is thread-local and never inherited by child threads; background work that needs
 * system privileges must enter its own system scope.
 */
public final class SystemPermissionContext {

    private static final ThreadLocal<Integer> DEPTH = new ThreadLocal<>();

    private SystemPermissionContext() {
    }

    /**
     * Returns {@code true} while the current thread is inside a system permission scope.
     */
    public static boolean isSystemCall() {
        Integer depth = DEPTH.get();
        return depth != null && depth > 0;
    }

    /**
     * Runs {@code action} with system permission privileges.
     */
    public static void runAsSystem(Runnable action) {
        Objects.requireNonNull(action, "action must not be null");
        enter();
        try {
            action.run();
        } finally {
            exit();
        }
    }

    /**
     * Calls {@code action} with system permission privileges and returns its result.
     */
    public static <T> T callAsSystem(Supplier<T> action) {
        Objects.requireNonNull(action, "action must not be null");
        enter();
        try {
            return action.get();
        } finally {
            exit();
        }
    }

    private static void enter() {
        Integer current = DEPTH.get();
        DEPTH.set(current == null ? 1 : current + 1);
    }

    private static void exit() {
        Integer current = DEPTH.get();
        if (current == null || current <= 1) {
            DEPTH.remove();
        } else {
            DEPTH.set(current - 1);
        }
    }
}
