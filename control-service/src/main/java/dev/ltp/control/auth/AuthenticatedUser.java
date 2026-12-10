package dev.ltp.control.auth;

import java.util.Collection;
import java.util.List;
import java.util.Objects;
import org.springframework.security.core.CredentialsContainer;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;

/**
 * The signed-in user as kept in the session. Two instances are equal when they belong to the same user
 * id, which the session registry relies on to find all sessions of one user. The password hash is
 * erased right after login, so it is never kept in the session.
 *
 * <p>A call with an API token (US-24) is signed in as the token's owner, with at most DEVELOPER rights and
 * the token's prefix in {@link #tokenPrefix()}; such a principal lives for one request only.
 */
public final class AuthenticatedUser implements UserDetails, CredentialsContainer {

    private final long id;
    private final String login;
    private final Role role;
    private final String tokenPrefix;
    private String passwordHash;

    AuthenticatedUser(long id, String login, Role role, String passwordHash) {
        this(id, login, role, passwordHash, null);
    }

    private AuthenticatedUser(long id, String login, Role role, String passwordHash, String tokenPrefix) {
        this.id = id;
        this.login = Objects.requireNonNull(login);
        this.role = Objects.requireNonNull(role);
        this.passwordHash = passwordHash;
        this.tokenPrefix = tokenPrefix;
    }

    static AuthenticatedUser of(User user) {
        return new AuthenticatedUser(user.getId(), user.getLogin(), user.getRole(), user.getPasswordHash());
    }

    /**
     * The owner of an API token for one request (US-24). Whatever the owner's role, a token never has more
     * than DEVELOPER rights: no user management, limits or audit log with a token.
     */
    public static AuthenticatedUser viaToken(User owner, String tokenPrefix) {
        return new AuthenticatedUser(owner.getId(), owner.getLogin(), Role.DEVELOPER, null, Objects.requireNonNull(tokenPrefix));
    }

    public long id() {
        return id;
    }

    public String login() {
        return login;
    }

    public Role role() {
        return role;
    }

    /** The prefix of the API token this call was signed in with ({@code ltp_Ab3dE9xY}); null for a password sign-in. */
    public String tokenPrefix() {
        return tokenPrefix;
    }

    /** True when this call was signed in with an API token rather than a password. */
    public boolean isToken() {
        return tokenPrefix != null;
    }

    @Override
    public Collection<? extends GrantedAuthority> getAuthorities() {
        return List.of(new SimpleGrantedAuthority(role.authority()));
    }

    @Override
    public String getPassword() {
        return passwordHash;
    }

    @Override
    public String getUsername() {
        return login;
    }

    @Override
    public void eraseCredentials() {
        passwordHash = null;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof AuthenticatedUser user && user.id == id;
    }

    @Override
    public int hashCode() {
        return Long.hashCode(id);
    }

    @Override
    public String toString() {
        return "AuthenticatedUser[id=" + id + ", login=" + login + ", role=" + role
                + (tokenPrefix == null ? "" : ", token=" + tokenPrefix) + "]";
    }
}
