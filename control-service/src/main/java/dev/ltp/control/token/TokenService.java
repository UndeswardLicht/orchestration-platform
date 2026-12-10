package dev.ltp.control.token;

import dev.ltp.control.audit.Audit;
import dev.ltp.control.auth.AuthenticatedUser;
import dev.ltp.control.auth.Role;
import dev.ltp.control.auth.User;
import dev.ltp.control.auth.UserAccessChanged;
import dev.ltp.control.auth.UserRepository;
import dev.ltp.control.config.ApiException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.context.event.EventListener;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * API tokens (US-24). DEVELOPERs and ADMINs create tokens; everyone lists and revokes only their own (an
 * admin does not see other users' tokens). Managing tokens needs a password sign-in: a token cannot list,
 * create or revoke tokens. A user whose role becomes VIEWER loses all tokens at once. Creating and revoking
 * are audited with the token's prefix, never the token.
 *
 * <p>{@link #authenticate} is the check behind {@code Authorization: Bearer}: the token must exist, be
 * neither revoked nor expired, and belong to an active DEVELOPER or ADMIN. It signs the call in as the owner
 * with DEVELOPER rights.
 */
@Service
public class TokenService {

    /** {@code last_used_at} is written at most this often per token. */
    static final Duration TOUCH_EVERY = Duration.ofMinutes(1);

    private final ApiTokenRepository tokens;
    private final UserRepository users;
    private final Audit audit;
    private final Clock clock;

    TokenService(ApiTokenRepository tokens, UserRepository users, Audit audit, Clock clock) {
        this.tokens = tokens;
        this.users = users;
        this.audit = audit;
        this.clock = clock;
    }

    /** Why a bearer token did not sign in; the text is the 401's detail. */
    public enum Refusal {
        MALFORMED("Not an LTP API token. Tokens start with ltp_ and are 47 characters long."),
        UNKNOWN("Unknown API token."),
        REVOKED("This API token was revoked. Create a new one on the API tokens page."),
        EXPIRED("This API token has expired. Create a new one on the API tokens page."),
        OWNER_NOT_ALLOWED("The owner of this API token may no longer use tokens.");

        private final String detail;

        Refusal(String detail) {
            this.detail = detail;
        }

        public String detail() {
            return detail;
        }
    }

    /** The outcome of a bearer check: a principal, or why there is none. */
    public record Check(AuthenticatedUser user, Refusal refusal) {

        static Check signedIn(AuthenticatedUser user) {
            return new Check(user, null);
        }

        static Check refused(Refusal refusal) {
            return new Check(null, refusal);
        }
    }

    @Transactional(readOnly = true)
    public List<TokenView> list(AuthenticatedUser user) {
        requirePassword(user, "list");
        Instant now = now();
        return tokens.findByOwner(user.id()).stream().map(token -> TokenView.of(token, now)).toList();
    }

    /** Creates a token; the answer holds the token itself, which is not stored and never shown again. */
    @Transactional
    public CreatedToken create(String rawName, TokenExpiry expiry, AuthenticatedUser user) {
        requirePassword(user, "create");
        String name = rawName == null ? "" : rawName.strip();
        if (name.isEmpty()) {
            throw ApiException.badRequest("name", "must not be blank");
        }
        if (name.length() > ApiToken.MAX_NAME) {
            throw ApiException.badRequest("name", "must be at most " + ApiToken.MAX_NAME + " characters");
        }
        User owner = users.findById(user.id())
                .filter(found -> !found.isDeleted())
                .orElseThrow(() -> ApiException.unauthorized("Sign in first."));
        String value = TokenValue.generate();
        Instant now = now();
        TokenExpiry lifetime = expiry == null ? TokenExpiry.DAYS_90 : expiry;
        ApiToken token = tokens.saveAndFlush(
                new ApiToken(owner, name, TokenValue.hash(value), TokenValue.prefix(value), now, lifetime.expiresAt(now)));
        Map<String, Object> details = details(token);
        details.put("expiresAt", token.getExpiresAt() == null ? "never" : token.getExpiresAt().toString());
        audit.record("token.created", user.login(), details);
        return new CreatedToken(value, TokenView.of(token, now));
    }

    /**
     * Revokes one of the user's own tokens; the next call with it gets 401. Revoking a revoked token changes
     * nothing. Another user's token is a 404, as if it did not exist.
     */
    @Transactional
    public void revoke(long id, AuthenticatedUser user) {
        requirePassword(user, "revoke");
        ApiToken token = tokens.findById(id)
                .filter(found -> found.getOwner().getId() == user.id())
                .orElseThrow(() -> ApiException.notFound("No API token of yours with id " + id));
        if (token.getRevokedAt() != null) {
            return;
        }
        token.revoke(now());
        audit.record("token.revoked", user.login(), details(token));
    }

    /**
     * A user who becomes a VIEWER may not hold tokens: all of them are revoked in the role change's
     * transaction, each audited with the reason.
     */
    @EventListener
    @Transactional
    public void on(UserAccessChanged event) {
        if (event.role() != Role.VIEWER) {
            return;
        }
        Instant now = now();
        for (ApiToken token : tokens.findUnrevokedByOwner(event.userId())) {
            token.revoke(now);
            Map<String, Object> details = details(token);
            details.put("reason", "role changed to VIEWER");
            Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
            if (authentication != null && authentication.getPrincipal() instanceof AuthenticatedUser admin) {
                audit.record("token.revoked", admin.login(), details);
            } else {
                audit.recordSystem("token.revoked", details);
            }
        }
    }

    /**
     * Checks a bearer token. Malformed text is refused without a database lookup. A successful check records
     * the use (at most once a minute) and signs in as the owner with DEVELOPER rights.
     */
    @Transactional
    public Check authenticate(String value) {
        if (!TokenValue.looksLikeToken(value)) {
            return Check.refused(Refusal.MALFORMED);
        }
        ApiToken token = tokens.findByHash(TokenValue.hash(value)).orElse(null);
        if (token == null || token.getOwner().isDeleted()) {
            return Check.refused(Refusal.UNKNOWN);
        }
        Instant now = now();
        switch (token.status(now)) {
            case REVOKED -> {
                return Check.refused(Refusal.REVOKED);
            }
            case EXPIRED -> {
                return Check.refused(Refusal.EXPIRED);
            }
            case ACTIVE -> {}
        }
        if (token.getOwner().getRole() == Role.VIEWER) {
            return Check.refused(Refusal.OWNER_NOT_ALLOWED);
        }
        tokens.touch(token.getId(), now, now.minus(TOUCH_EVERY));
        return Check.signedIn(AuthenticatedUser.viaToken(token.getOwner(), token.getPrefix()));
    }

    private static void requirePassword(AuthenticatedUser user, String what) {
        if (user.isToken()) {
            throw ApiException.forbidden("API tokens cannot " + what + " API tokens. Sign in with your password.");
        }
    }

    private static Map<String, Object> details(ApiToken token) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("tokenId", token.getId());
        details.put("prefix", token.getPrefix());
        details.put("name", token.getName());
        return details;
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }
}
