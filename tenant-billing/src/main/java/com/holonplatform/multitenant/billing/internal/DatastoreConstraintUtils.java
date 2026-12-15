package com.holonplatform.multitenant.billing.internal;

import java.sql.SQLException;
import java.util.Locale;

/**
 * Walks a persistence exception's cause chain looking for a unique/primary-key constraint
 * violation.
 *
 * <p>The same check exists in {@code TenantDetailsDatastoreHelper} and must not be replaced by
 * catching a single framework exception type: Holon wraps JPA/Hibernate exceptions in its own
 * datastore exception, Hibernate wraps the JDBC {@link SQLException}, and the constraint detail
 * lives at the bottom of the chain. SQLState {@code 23xxx} is the portable signal (both H2 and
 * PostgreSQL); the class/message checks cover providers that do not surface SQLState.
 */
public final class DatastoreConstraintUtils {

    private DatastoreConstraintUtils() {
    }

    public static boolean isConstraintViolation(Throwable throwable) {
        Throwable current = throwable;
        while (current != null) {
            if (current instanceof SQLException sql) {
                String state = sql.getSQLState();
                if (state != null && state.startsWith("23")) {
                    return true;
                }
            }
            String simpleName = current.getClass().getSimpleName();
            if (simpleName.contains("ConstraintViolation")
                    || simpleName.contains("DataIntegrityViolation")
                    || simpleName.contains("DuplicateKey")) {
                return true;
            }
            String message = current.getMessage();
            if (message != null) {
                String lower = message.toLowerCase(Locale.ROOT);
                if (lower.contains("unique constraint") || lower.contains("primary key violation")
                        || lower.contains("duplicate key") || lower.contains("constraint violation")) {
                    return true;
                }
            }
            current = current.getCause();
        }
        return false;
    }
}
