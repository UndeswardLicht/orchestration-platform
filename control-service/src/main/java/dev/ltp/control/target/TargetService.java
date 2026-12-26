package dev.ltp.control.target;

import dev.ltp.control.audit.Audit;
import dev.ltp.control.auth.AuthenticatedUser;
import dev.ltp.control.auth.User;
import dev.ltp.control.auth.UserRepository;
import dev.ltp.control.config.ApiException;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Targets and their ownership checks (US-21). Rights (decision D12): DEVELOPERs and ADMINs add hosts; only
 * the creator of a target and admins verify or delete it; every DEVELOPER and ADMIN may run against any
 * verified host; everyone may read the list. Every addition, check and deletion is audited (NFR-06).
 *
 * <p>A check talks to the host (up to 5 s for HTTPS, 5 s for HTTP, 3 s for DNS), so it runs outside any
 * transaction; only its outcome is written, under a row lock, afterwards.
 */
@Service
public class TargetService {

    private static final Logger log = LoggerFactory.getLogger(TargetService.class);

    private final TargetRepository targets;
    private final UserRepository users;
    private final HttpFileCheck fileCheck;
    private final DnsTxtCheck dnsCheck;
    private final Audit audit;
    private final Clock clock;
    private final ApplicationEventPublisher events;
    private final TransactionTemplate tx;

    TargetService(
            TargetRepository targets,
            UserRepository users,
            HttpFileCheck fileCheck,
            DnsTxtCheck dnsCheck,
            Audit audit,
            Clock clock,
            ApplicationEventPublisher events,
            PlatformTransactionManager transactions) {
        this.targets = targets;
        this.users = users;
        this.fileCheck = fileCheck;
        this.dnsCheck = dnsCheck;
        this.audit = audit;
        this.clock = clock;
        this.events = events;
        this.tx = new TransactionTemplate(transactions);
    }

    @Transactional(readOnly = true)
    public List<TargetView> list(AuthenticatedUser viewer) {
        return targets.findAllLive().stream().map(target -> TargetView.of(target, viewer)).toList();
    }

    @Transactional(readOnly = true)
    public TargetView get(long id, AuthenticatedUser viewer) {
        return TargetView.of(targets.findLive(id).orElseThrow(() -> notFound(id)), viewer);
    }

    /** Adds a host with a new token. A host that already has a live target is a 409 naming that target. */
    @Transactional
    public TargetView create(String rawHost, AuthenticatedUser user) {
        String host = TargetHost.parse(rawHost);
        targets.findLiveByHost(host).ifPresent(existing -> {
            throw alreadyAdded(host, existing.getId());
        });
        Target target;
        try {
            target = targets.saveAndFlush(new Target(host, TargetToken.generate(), user(user.id()), now()));
        } catch (DataIntegrityViolationException e) {
            // Another request added the same host in the meantime (targets_host_live_uq)
            throw ApiException.conflict("Host '" + host + "' was added by someone else at the same moment. Reload the list.");
        }
        audit.record("target.created", user.login(), details(target));
        return TargetView.of(target, user);
    }

    /**
     * Checks the token now: {@code method} null tries the file (HTTPS, then HTTP), then DNS. The first success
     * verifies the target for good (D13); a failure is stored as {@code lastError} and leaves a verified
     * target verified. Answers the target as it is after the check.
     */
    public TargetView verify(long id, VerificationMethod method, AuthenticatedUser user) {
        Target before = tx.execute(status -> {
            Target target = targets.findLive(id).orElseThrow(() -> notFound(id));
            requireManage(target, user, "verify");
            return target;
        });
        CheckResult result = check(before.getHost(), before.getToken(), method);
        return tx.execute(status -> {
            Target target = targets.lockById(id).filter(t -> !t.isDeleted()).orElseThrow(() -> notFound(id));
            Map<String, Object> details = details(target);
            if (result.isFound()) {
                boolean already = target.isVerified();
                target.passed(result.foundBy(), now());
                details.put("method", result.foundBy());
                if (already) {
                    details.put("alreadyVerified", true);
                }
                audit.record("target.verified", user.login(), details);
            } else {
                target.failed(result.error(), now());
                details.put("error", target.getLastError());
                audit.record("target.verification_failed", user.login(), details);
            }
            log.info("Target {} ({}) checked by '{}': {}", id, target.getHost(), user.login(),
                    result.isFound() ? "token found by " + result.foundBy() : result.error());
            targets.flush();
            return TargetView.of(target, user);
        });
    }

    /**
     * Marks the target deleted; runs keep their reference. Its owner no longer allows load on the host, so the
     * runs that are loading it are cancelled in the same transaction (DEF-14, {@link TargetDeleted}). The row lock
     * makes a run start of the same moment either finish first, and be cancelled too, or find no target. A new
     * target for the host gets a new token.
     */
    @Transactional
    public void delete(long id, AuthenticatedUser user) {
        Target target = targets.lockById(id).filter(t -> !t.isDeleted()).orElseThrow(() -> notFound(id));
        requireManage(target, user, "delete");
        User by = user(user.id());
        Instant now = now();
        target.delete(by, now);
        audit.record("target.deleted", user.login(), details(target));
        events.publishEvent(new TargetDeleted(id, by, now));
    }

    /**
     * For the run start (US-21): the live target of {@code host}, share-locked until the caller's transaction
     * ends, so it cannot be deleted while the run is being saved.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<Target> holdLiveTarget(String host) {
        return targets.shareLiveByHost(host);
    }

    private CheckResult check(String host, String token, VerificationMethod method) {
        if (method == VerificationMethod.DNS) {
            return dnsCheck.check(host, token);
        }
        CheckResult file = fileCheck.check(host, token);
        if (file.isFound() || method == VerificationMethod.HTTP) {
            return file;
        }
        CheckResult dns = dnsCheck.check(host, token);
        return dns.isFound() ? dns : CheckResult.notFound(file.error() + "; " + dns.error());
    }

    private static void requireManage(Target target, AuthenticatedUser user, String what) {
        if (!TargetView.mayManage(target, user)) {
            throw ApiException.forbidden("Only the user who added host '" + target.getHost() + "', or an administrator, may "
                    + what + " it.");
        }
    }

    private static Map<String, Object> details(Target target) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("target", target.getId());
        details.put("host", target.getHost());
        return details;
    }

    private User user(long id) {
        return users.findById(id)
                .orElseThrow(() -> ApiException.unauthorized("Your account no longer exists. Sign in again."));
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    static ApiException alreadyAdded(String host, long id) {
        return ApiException.conflict("Host '" + host + "' is already added (target " + id + "). Verify it there, or ask "
                + "the user who added it or an administrator.");
    }

    private static ApiException notFound(long id) {
        return ApiException.notFound("No target with id " + id);
    }
}
