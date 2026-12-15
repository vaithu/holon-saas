package com.holonplatform.multitenant.users;

import com.holonplatform.core.property.BooleanProperty;
import com.holonplatform.core.property.NumericProperty;
import com.holonplatform.core.property.TemporalProperty;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TenantUserPropertiesTest {

    @Test
    @DisplayName("identity and lockout fields are exposed in the Holon property model")
    void identityPropertiesAreDeclared() {
        assertThat(TenantUserProperties.EMAIL_VERIFIED).isInstanceOf(BooleanProperty.class);
        assertThat(TenantUserProperties.FAILED_LOGIN_ATTEMPTS).isInstanceOf(NumericProperty.class);
        assertThat(TenantUserProperties.LOCKED_UNTIL).isInstanceOf(TemporalProperty.class);
    }
}
