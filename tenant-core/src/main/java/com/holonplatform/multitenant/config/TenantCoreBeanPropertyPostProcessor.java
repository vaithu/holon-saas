package com.holonplatform.multitenant.config;

import com.holonplatform.core.beans.BeanProperty;
import com.holonplatform.core.beans.BeanPropertyPostProcessor;
import com.holonplatform.core.beans.IgnoreMode;

import jakarta.annotation.Priority;

/**
 * The rule that keeps purely-computed accessors out of Holon's bean property model, registered with
 * every {@code BeanIntrospector} instance rather than with one.
 *
 * <p>Holon keeps one introspector per class loader and builds each of them by loading
 * {@link BeanPropertyPostProcessor} implementations with {@link java.util.ServiceLoader} against
 * that class loader. Registering the rule programmatically (see
 * {@link TenantCoreBeanPropertyFix}) therefore only reaches the instance of the class loader that
 * was current at registration time - the application class loader during start-up - while a
 * request thread runs with the servlet container's web application class loader and gets an
 * unpatched instance. That is why a read of {@code TenantUser} or {@code Subscription} could still
 * fail at runtime with {@code Could not resolve attribute 'active'}, long after the rule had been
 * registered. Declaring this class as a service is what makes the rule apply to every instance,
 * including the ones created later on another class loader.
 *
 * <p>The rule itself is unchanged and is documented on {@link TenantCoreBeanPropertyFix}: a
 * property with neither a backing field nor a write method can never legitimately be written by a
 * Datastore operation, and a field the persistence provider marks {@code @Transient} has no
 * business in the Datastore's property model either.
 *
 * <p>It runs last ({@link Integer#MAX_VALUE}): Holon sorts post-processors by
 * {@link Priority} ascending, and the JPA transient processor downgrades a {@code @Transient}
 * property to {@code IGNORE_INCLUDE_NESTED} - a mode that has no effect on a scalar property - so
 * this rule has to be applied after it to exclude the property outright.
 */
@Priority(Integer.MAX_VALUE)
public class TenantCoreBeanPropertyPostProcessor implements BeanPropertyPostProcessor {

    /** Public no-arg constructor, required by {@link java.util.ServiceLoader}. */
    public TenantCoreBeanPropertyPostProcessor() {
        super();
    }

    @Override
    public BeanProperty.Builder<?> processBeanProperty(BeanProperty.Builder<?> builder, Class<?> beanOrNestedClass) {
        if (builder.getField().isEmpty() && builder.getWriteMethod().isEmpty()) {
            builder.ignoreMode(IgnoreMode.IGNORE_PROPERTY);
            return builder;
        }
        // A field marked @jakarta.persistence.Transient is, by the JPA contract, not persisted.
        // Holon's own JPA post-processor only downgrades it to IGNORE_INCLUDE_NESTED, which is
        // a no-op for a scalar property - so the Datastore would still try to read and write it
        // (e.g. UserInvitation#rawToken, which must never reach the database). Exclude it
        // outright instead; a property the persistence provider ignores has no business in the
        // Datastore's property model either.
        if (builder.getField().isPresent()
                && builder.getField().get().isAnnotationPresent(jakarta.persistence.Transient.class)) {
            builder.ignoreMode(IgnoreMode.IGNORE_PROPERTY);
        }
        return builder;
    }
}
