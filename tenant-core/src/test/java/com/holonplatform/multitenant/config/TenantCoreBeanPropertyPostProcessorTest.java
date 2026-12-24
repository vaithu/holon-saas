package com.holonplatform.multitenant.config;

import com.holonplatform.core.beans.BeanIntrospector;
import com.holonplatform.core.beans.BeanPropertySet;
import com.holonplatform.multitenant.TenantDetails;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The rule has to hold for every introspector instance, not only for the one that was current when
 * it was registered: Holon keeps an instance per class loader, and a request thread runs with the
 * servlet container's class loader rather than the one the application started with.
 */
class TenantCoreBeanPropertyPostProcessorTest {

    @Test
    void aFreshIntrospectorForAnotherClassLoaderExcludesComputedGetters() {
        // A class loader of its own, so Holon builds a new introspector instance for it rather
        // than handing back the one the other tests use.
        ClassLoader other = new ClassLoader(getClass().getClassLoader()) {
            // nothing to override: delegation is all this loader has to do
        };

        BeanPropertySet<TenantDetails> set = BeanIntrospector.getDefault(other).getPropertySet(TenantDetails.class);

        assertThat(set.stream().map(property -> property.getName())).doesNotContain("active");
    }

    @Test
    void theServiceIsDeclaredForTheServiceLoader() {
        // The instance above only carries the rule because this class is declared as a service;
        // without the declaration the read would fail the way it does at runtime.
        assertThat(getClass().getClassLoader()
                .getResource("META-INF/services/com.holonplatform.core.beans.BeanPropertyPostProcessor"))
                .isNotNull();
    }
}
