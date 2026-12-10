package dev.ltp.control.audit;

import jakarta.servlet.http.HttpServletRequest;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import tools.jackson.databind.json.JsonMapper;

/**
 * Audit trail of misuse- and security-relevant actions (NFR-06): run starts and refusals, limit
 * changes, user changes, failed sign-ins, and later cancels, reassignments and target verification.
 *
 * <p>Each entry is a row of {@code audit_log} (V7), readable by admins on the audit page, and also one
 * log line of the logger {@code ltp.audit}, for example
 *
 * <pre>action=run.refused user=dana reason=max_rps requested=2000 limit=1000</pre>
 *
 * <p>Two ways to write, chosen by what the caller does next:
 *
 * <ul>
 *   <li>{@link #record} and {@link #recordSystem} join the caller's transaction: the entry exists
 *       exactly when the action it describes was committed.
 *   <li>{@link #recordRefusal} and {@link #recordSignInFailure} commit on their own, because the caller
 *       throws right after and its transaction is rolled back; the attempt must stay on record.
 * </ul>
 */
@Component
public class Audit {

    public static final String LOGGER = "ltp.audit";

    /** k6 of a run sent a request to a host other than the run's verified target (T-06). */
    public static final String EGRESS_VIOLATION = "egress.violation";

    /**
     * Request attribute with the prefix of the API token the current call was signed in with (US-24), set by
     * the token filter. A user action recorded during such a call is a {@link ActorKind#TOKEN} entry: the
     * owner's login as actor, and the prefix (never the token) as the last detail {@code token}.
     */
    public static final String TOKEN_PREFIX_ATTRIBUTE = Audit.class.getName() + ".tokenPrefix";

    /** Who acted: a signed-in user, someone not (yet) signed in, the platform itself, or an API token. */
    public enum ActorKind {
        USER,
        ANONYMOUS,
        SYSTEM,
        TOKEN
    }

    /** {@code audit_log.actor} is {@code varchar(100)}, {@code ip} {@code varchar(45)} (IPv6 text). */
    static final int MAX_ACTOR = 100;

    static final int MAX_IP = 45;

    private static final Logger log = LoggerFactory.getLogger(LOGGER);

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final Clock clock;
    private final TransactionTemplate joining;
    private final TransactionTemplate independent;

    Audit(JdbcClient jdbc, JsonMapper json, Clock clock, PlatformTransactionManager transactions) {
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
        this.joining = new TransactionTemplate(transactions);
        this.independent = new TransactionTemplate(transactions);
        this.independent.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /**
     * Records an action of the signed-in user {@code user} that is part of the caller's transaction.
     * {@code details} keep their order.
     */
    public void record(String action, String user, Map<String, ?> details) {
        write(joining, action, ActorKind.USER, user, details);
    }

    /** Records an action the platform took by itself (a job, a watchdog), in the caller's transaction. */
    public void recordSystem(String action, Map<String, ?> details) {
        write(joining, action, ActorKind.SYSTEM, null, details);
    }

    /**
     * Records a refused action of {@code user} in its own transaction, so the entry stays although the
     * caller's transaction is rolled back by the refusal.
     */
    public void recordRefusal(String action, String user, Map<String, ?> details) {
        write(independent, action, ActorKind.USER, user, details);
    }

    /** Records a failed sign-in for the login that was tried, in its own transaction. */
    public void recordSignInFailure(String attemptedLogin, Map<String, ?> details) {
        write(independent, "auth.sign_in_failed", ActorKind.ANONYMOUS, attemptedLogin, details);
    }

    private void write(TransactionTemplate tx, String action, ActorKind actorKind, String actor, Map<String, ?> details) {
        Map<String, Object> all = new LinkedHashMap<>(details);
        String tokenPrefix = tokenPrefix();
        boolean viaToken = actorKind == ActorKind.USER && tokenPrefix != null;
        if (viaToken) {
            all.put("token", tokenPrefix);
        }
        ActorKind kind = viaToken ? ActorKind.TOKEN : actorKind;
        String who = kind == ActorKind.SYSTEM ? null : actor(actor);
        String ip = clientIp();
        Instant at = clock.instant().truncatedTo(ChronoUnit.MICROS);
        String facts = json.writeValueAsString(all);
        tx.executeWithoutResult(status -> jdbc.sql("""
                        insert into audit_log (at, action, actor_kind, actor, ip, details)
                        values (:at, :action, :kind, :actor, :ip, cast(:details as json))""")
                .param("at", Timestamp.from(at))
                .param("action", action)
                .param("kind", kind.name())
                .param("actor", who)
                .param("ip", ip)
                .param("details", facts)
                .update());
        log(action, kind, who, all);
    }

    private static void log(String action, ActorKind kind, String actor, Map<String, ?> details) {
        String rest = details.entrySet().stream()
                .map(entry -> " " + entry.getKey() + "=" + value(entry.getValue()))
                .collect(Collectors.joining());
        String who = switch (kind) {
            case ANONYMOUS -> " login=" + value(actor);
            case USER, TOKEN -> " user=" + value(actor);
            case SYSTEM -> " by=system";
        };
        log.info("action={}{}{}", action, who, rest);
    }

    /** Never blank, at most {@value #MAX_ACTOR} characters (a failed sign-in may try any text). */
    private static String actor(String actor) {
        String text = actor == null ? "" : actor.strip();
        if (text.isEmpty()) {
            return "?";
        }
        return text.length() > MAX_ACTOR ? text.substring(0, MAX_ACTOR) : text;
    }

    /**
     * The client address of the current HTTP request, or null outside a request (jobs). Behind Caddy the
     * address comes from X-Forwarded-For ({@code server.forward-headers-strategy: native}).
     */
    private static String clientIp() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes) {
            HttpServletRequest request = attributes.getRequest();
            String ip = request.getRemoteAddr();
            if (ip != null && !ip.isBlank()) {
                return ip.length() > MAX_IP ? ip.substring(0, MAX_IP) : ip;
            }
        }
        return null;
    }

    /** The prefix of the API token of the current request, or null (password sign-in, jobs). */
    private static String tokenPrefix() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes
                && attributes.getRequest().getAttribute(TOKEN_PREFIX_ATTRIBUTE) instanceof String prefix) {
            return prefix;
        }
        return null;
    }

    private static String value(Object value) {
        String text = String.valueOf(value);
        if (text.isEmpty() || text.chars().anyMatch(c -> c <= ' ' || c == '"' || c == '=')) {
            return '"' + text.replace("\\", "\\\\").replace("\"", "\\\"").replaceAll("[\r\n\t]", " ") + '"';
        }
        return text;
    }
}
