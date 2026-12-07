package dev.ltp.control.auth;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** The role constants used where an enum value cannot be (annotations) stay in step with the enum. */
class RoleTest {

    @Test
    void preAuthorizeChecksNameTheRoles() {
        assertThat(Role.IS_ADMIN).isEqualTo("hasRole('" + Role.ADMIN.name() + "')");
        assertThat(Role.IS_DEVELOPER).isEqualTo("hasRole('" + Role.DEVELOPER.name() + "')");
    }

    @Test
    void authorityIsThePrefixedName() {
        assertThat(Role.VIEWER.authority()).isEqualTo("ROLE_VIEWER");
        assertThat(Role.ADMIN.authority()).startsWith(Role.AUTHORITY_PREFIX);
    }
}
