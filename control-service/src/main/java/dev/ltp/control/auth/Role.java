package dev.ltp.control.auth;

/**
 * User roles (US-23). Stored as text; the database allows only these three values. ADMIN may do
 * everything a DEVELOPER may, and a DEVELOPER everything a VIEWER may (role hierarchy in SecurityConfig).
 */
public enum Role {
    ADMIN,
    DEVELOPER,
    VIEWER;

    /** Prefix Spring Security puts before a role name to make its authority ({@code ROLE_ADMIN}). */
    public static final String AUTHORITY_PREFIX = "ROLE_";

    /**
     * {@code @PreAuthorize} checks. Annotation values must be compile-time constants, so they cannot call
     * {@link #name()}; {@code RoleTest} keeps them in step with the enum.
     */
    public static final String IS_ADMIN = "hasRole('ADMIN')";

    /** See {@link #IS_ADMIN}. */
    public static final String IS_DEVELOPER = "hasRole('DEVELOPER')";

    /** The Spring Security authority of this role, e.g. {@code ROLE_VIEWER}. */
    public String authority() {
        return AUTHORITY_PREFIX + name();
    }
}
