package dev.ltp.control.run;

import dev.ltp.common.segment.SegmentMath;
import dev.ltp.control.admin.LimitsService;
import dev.ltp.control.admin.RunLimits;
import dev.ltp.control.admin.SettingKeys;
import dev.ltp.control.audit.Audit;
import dev.ltp.control.auth.User;
import dev.ltp.control.baseline.BaselineService;
import dev.ltp.control.auth.UserRepository;
import dev.ltp.control.config.ApiException;
import dev.ltp.control.metrics.ClusterService;
import dev.ltp.control.metrics.MetricsService;
import dev.ltp.control.regression.VerdictService;
import dev.ltp.control.scenario.ScenarioRepository;
import dev.ltp.control.scenario.ScenarioVersion;
import dev.ltp.control.scenario.ScenarioVersionRepository;
import dev.ltp.control.target.Target;
import dev.ltp.control.target.TargetDeleted;
import dev.ltp.control.target.TargetService;
import dev.ltp.control.worker.Worker;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Configures and starts runs (US-03) and reads them back. Starting checks everything before anything is
 * saved: scenario version, target URL and a verified target for its host (US-21), load profile, the administrator's
 * limits (US-22), and enough free workers (decision D2: too few is a 409, never a queue). Then it saves
 * the run as QUEUED with one segment per worker; {@link RunCoordinator} takes it from there.
 *
 * <p>Accepted starts and starts refused for the host (unknown or not verified) or a limit go to the {@link Audit} log
 * (NFR-06); plain input mistakes and too few free workers do not.
 */
@Service
public class RunService {

    private static final Logger log = LoggerFactory.getLogger(RunService.class);

    static final int MAX_PAGE_SIZE = 100;

    /** What a caller asks for; {@code scenarioVersion == null} means the latest version. */
    public record StartRun(
            long scenarioId, Integer scenarioVersion, String targetUrl, LoadProfile profile, int durationSec, int workers) {}

    private final RunRepository runs;
    private final RunSegmentRepository segments;
    private final SegmentAttemptRepository attempts;
    private final FreeWorkers freeWorkers;
    private final ScenarioRepository scenarios;
    private final ScenarioVersionRepository versions;
    private final UserRepository users;
    private final TargetService targets;
    private final LimitsService limits;
    private final Audit audit;
    private final Clock clock;
    private final MetricsService metrics;
    private final ClusterService cluster;
    private final BaselineService baselines;
    private final VerdictService verdicts;
    private final RunListQuery listQuery;

    RunService(
            RunRepository runs,
            RunSegmentRepository segments,
            SegmentAttemptRepository attempts,
            FreeWorkers freeWorkers,
            ScenarioRepository scenarios,
            ScenarioVersionRepository versions,
            UserRepository users,
            TargetService targets,
            LimitsService limits,
            Audit audit,
            Clock clock,
            MetricsService metrics,
            ClusterService cluster,
            BaselineService baselines,
            VerdictService verdicts,
            RunListQuery listQuery) {
        this.runs = runs;
        this.segments = segments;
        this.attempts = attempts;
        this.freeWorkers = freeWorkers;
        this.scenarios = scenarios;
        this.versions = versions;
        this.users = users;
        this.targets = targets;
        this.limits = limits;
        this.audit = audit;
        this.clock = clock;
        this.metrics = metrics;
        this.cluster = cluster;
        this.baselines = baselines;
        this.verdicts = verdicts;
        this.listQuery = listQuery;
    }

    @Transactional
    public RunStarted start(StartRun request, long userId, RunSource source) {
        User user = users.findById(userId)
                .orElseThrow(() -> ApiException.unauthorized("Your account no longer exists. Sign in again."));
        ScenarioVersion version = version(request.scenarioId(), request.scenarioVersion());
        TargetUrl target = parseTarget(request.targetUrl(), user);
        Target verified = verifiedTarget(target.host(), user);
        checkProfile(request.profile(), request.workers());
        RunLimits limit = limits.current();
        checkLimits(request, limit, user);

        List<Worker> workers = freeWorkers.lock(request.workers(), limit.k6Cpus(), limit.k6MemoryMb());
        if (workers.size() < request.workers()) {
            throw ApiException.conflict(tooFewWorkers(request.workers(), limit));
        }

        Instant now = now();
        Run run = new Run(
                version, target, verified.getId(), request.profile(), request.durationSec(), request.workers(), limit, user, source, now);
        try {
            runs.save(run);
            String sequence = SegmentMath.sequence(workers.size());
            for (int i = 0; i < workers.size(); i++) {
                segments.save(new RunSegment(run, i, SegmentMath.segment(i, workers.size()), sequence, workers.get(i), now));
            }
            segments.flush();
        } catch (DataIntegrityViolationException e) {
            // Safety net behind the row locks: unique index run_segments_one_active_per_worker_uq
            throw ApiException.conflict("Another run took one of the free workers at the same moment. Try again.");
        }
        log.info(
                "Run {} QUEUED by '{}': scenario {} v{}, {} against {}, {} s on workers {}",
                run.getId(),
                user.getLogin(),
                version.getScenario().getId(),
                version.getVersion(),
                request.profile().typeName(),
                target.url(),
                request.durationSec(),
                workers.stream().map(Worker::getName).collect(Collectors.joining(", ")));
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("run", run.getId());
        details.put("scenario", version.getScenario().getId());
        details.put("version", version.getVersion());
        details.put("host", target.host());
        details.put("target", verified.getId());
        details.put("profile", request.profile().typeName());
        request.profile().requestedRate().ifPresent(rate -> details.put("rate", rate));
        details.put("durationSec", request.durationSec());
        details.put("workers", request.workers());
        details.put("rpsLimit", limit.maxRps());
        details.put("k6Cpus", limit.k6Cpus().toPlainString());
        details.put("k6MemoryMb", limit.k6MemoryMb());
        details.put("warmupSec", limit.warmupSec());
        details.put("source", source);
        audit.record("run.started", user.getLogin(), details);
        return new RunStarted(run.getId(), run.getStatus());
    }

    /**
     * Cancels a QUEUED or RUNNING run (US-04): it is CANCELLING, and {@link RunCoordinator} tells its
     * workers to stop k6 with their next heartbeat. A run that is already CANCELLING is returned as it is;
     * an ended run is a 409. Any DEVELOPER or ADMIN may cancel any run (decision D5 of the Sprint 3 plan);
     * the audit log says who.
     */
    @Transactional
    public RunSummary cancel(long id, long userId) {
        User user = users.findById(userId)
                .orElseThrow(() -> ApiException.unauthorized("Your account no longer exists. Sign in again."));
        Run run = runs.lockById(id).orElseThrow(() -> ApiException.notFound("No run with id " + id));
        if (run.getStatus() == RunStatus.CANCELLING) {
            return RunSummary.of(run, false);
        }
        if (!run.getStatus().isActive()) {
            throw ApiException.conflict("Run " + id + " has already ended (" + run.getStatus()
                    + "); only a QUEUED or RUNNING run can be cancelled.");
        }
        requestCancel(run, user, now(), Map.of());
        return RunSummary.of(run, false);
    }

    /**
     * Cancels every QUEUED and RUNNING run of a target that is being deleted (DEF-14), whoever started them: the
     * host may no longer be loaded. In the deleting transaction, and with its time as the time of the cancel, by
     * which {@link RunDetails#cancelledWithTarget} knows these runs.
     */
    @EventListener
    @Transactional(propagation = Propagation.MANDATORY)
    public void cancelRunsOf(TargetDeleted deleted) {
        for (Run run : runs.lockStoppableOfTarget(deleted.targetId())) {
            requestCancel(run, deleted.by(), deleted.at(), Map.of("reason", "target_deleted", "target", deleted.targetId()));
        }
    }

    private void requestCancel(Run run, User user, Instant at, Map<String, ?> why) {
        RunStatus previous = run.getStatus();
        run.requestCancel(user, at);
        log.info("Run {} CANCELLING: cancelled by '{}' while {} {}", run.getId(), user.getLogin(), previous, why);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("run", run.getId());
        details.put("status", previous);
        details.put("host", run.getTargetHost());
        details.putAll(new TreeMap<>(why));
        audit.record("run.cancelled", user.getLogin(), details);
    }

    /**
     * One page of the run list, newest first, with the filters that are set (US-03 status, US-18 history of a
     * scenario by status, verdict and time). An unknown scenario simply has no runs.
     */
    @Transactional(readOnly = true)
    public RunPage list(RunFilter filter, int page, int size) {
        if (page < 0) {
            throw ApiException.badRequest("page", "must be at least 0");
        }
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw ApiException.badRequest("size", "must be between 1 and " + MAX_PAGE_SIZE);
        }
        if ((long) page * size > Integer.MAX_VALUE) {
            throw ApiException.badRequest("page", "is beyond the last run");
        }
        if (filter.from() != null && filter.to() != null && !filter.from().isBefore(filter.to())) {
            throw ApiException.badRequest("to", "must be after 'from'");
        }
        Page<Run> found = listQuery.page(filter, page, size);
        Set<Long> baselineRuns = baselines.activeRunIds(found.map(Run::getId).getContent());
        return new RunPage(found.map(run -> RunSummary.of(run, baselineRuns.contains(run.getId()))).getContent(), page, size,
                found.getTotalElements());
    }

    @Transactional(readOnly = true)
    public RunDetails get(long id) {
        Run run = runs.findDetailsById(id).orElseThrow(() -> ApiException.notFound("No run with id " + id));
        return RunDetails.of(run, segments.findByRunId(id), attempts.findByRunId(id), metrics.perSegment(id),
                cluster.summary(id).map(RunResults.Summary::of).orElse(null),
                baselines.active(run.getScenarioVersion().getScenario().getId()).orElse(null),
                verdicts.view(id).orElse(null),
                runs.isCancelledWithTarget(id));
    }

    /** The run's cluster seconds (US-10), oldest first. */
    @Transactional(readOnly = true)
    public List<RunResults.Second> seconds(long id) {
        if (!runs.existsById(id)) {
            throw ApiException.notFound("No run with id " + id);
        }
        return cluster.seconds(id).stream().map(RunResults.Second::of).toList();
    }

    private ScenarioVersion version(long scenarioId, Integer number) {
        if (number == null) {
            return versions.findTopByScenarioIdOrderByVersionDesc(scenarioId)
                    .orElseThrow(() -> ApiException.notFound("No scenario with id " + scenarioId));
        }
        if (!scenarios.existsById(scenarioId)) {
            throw ApiException.notFound("No scenario with id " + scenarioId);
        }
        return versions.findByScenarioIdAndVersion(scenarioId, number)
                .orElseThrow(() -> ApiException.notFound("Scenario " + scenarioId + " has no version " + number));
    }

    /** Each worker needs at least one VU, or its k6 would have nothing to run. */
    private static void checkProfile(LoadProfile profile, int workers) {
        switch (profile) {
            case LoadProfile.ConstantVus p -> {
                if (p.vus() < workers) {
                    throw ApiException.badRequest("profile.vus", atLeastOnePerWorker(workers));
                }
            }
            case LoadProfile.ConstantArrivalRate p -> {
                if (p.preAllocatedVus() < workers) {
                    throw ApiException.badRequest("profile.preAllocatedVus", atLeastOnePerWorker(workers));
                }
                if (p.maxVus() != null && p.maxVus() < p.preAllocatedVus()) {
                    throw ApiException.badRequest("profile.maxVus", "must be at least preAllocatedVus (" + p.preAllocatedVus() + ")");
                }
            }
        }
    }

    /**
     * The administrator's limits (US-22, NFR-06). A constant-VU profile has no request rate known before
     * the start; k6's {@code --rps} caps it at run time. An arrival-rate profile starts at least one
     * request per iteration, so its rate is compared with the RPS limit.
     */
    private void checkLimits(StartRun request, RunLimits limit, User user) {
        if (request.durationSec() > limit.maxDurationSec()) {
            refused(user, SettingKeys.MAX_DURATION_SEC, Map.of("requested", request.durationSec(), "limit", limit.maxDurationSec()));
            throw ApiException.limitExceeded(
                    "durationSec",
                    "must be at most " + limit.maxDurationSec() + " s (" + human(limit.maxDurationSec())
                            + "), the longest run an administrator allows",
                    "The run is longer than the limit of " + human(limit.maxDurationSec())
                            + " per run set by an administrator.",
                    SettingKeys.MAX_DURATION_SEC,
                    limit.maxDurationSec(),
                    request.durationSec());
        }
        int rate = request.profile().requestedRate().orElse(0);
        if (rate > limit.maxRps()) {
            refused(user, SettingKeys.MAX_RPS, Map.of("requested", rate, "limit", limit.maxRps()));
            throw ApiException.limitExceeded(
                    "profile.rate",
                    "must be at most " + limit.maxRps() + " iterations/s: every iteration sends at least one request, "
                            + "and an administrator allows at most " + limit.maxRps() + " requests/s per run",
                    "The run asks for " + rate + " requests/s, more than the limit of " + limit.maxRps()
                            + " requests/s per run set by an administrator.",
                    SettingKeys.MAX_RPS,
                    limit.maxRps(),
                    rate);
        }
        if (request.workers() > limit.maxRps()) {
            refused(user, SettingKeys.MAX_RPS, Map.of("workers", request.workers(), "limit", limit.maxRps()));
            throw ApiException.limitExceeded(
                    "workers",
                    "must be at most " + limit.maxRps() + ", so each worker gets at least 1 request/s of the limit of "
                            + limit.maxRps() + " requests/s per run",
                    "The limit of " + limit.maxRps() + " requests/s per run cannot be split over " + request.workers()
                            + " workers.",
                    SettingKeys.MAX_RPS,
                    limit.maxRps(),
                    request.workers());
        }
    }

    /** Why the run cannot have its workers: too few free, or free ones too small for k6 (US-08). */
    private String tooFewWorkers(int requested, RunLimits limit) {
        String asked = requested + (requested == 1 ? " worker was" : " workers were") + " requested, but only ";
        long free = freeWorkers.count();
        long bigEnough = freeWorkers.countBigEnough(limit.k6Cpus(), limit.k6MemoryMb());
        if (bigEnough < free && free >= requested) {
            return asked + bigEnough + " of the " + free + " free workers "
                    + (bigEnough == 1 ? "has" : "have") + " the " + cpus(limit.k6Cpus()) + " and "
                    + limit.k6MemoryMb() + " MB that k6 gets on each worker (set by an administrator). "
                    + "Start larger workers, ask for fewer, or ask an administrator to lower the k6 resources.";
        }
        return asked + free + (free == 1 ? " is" : " are")
                + " free (ONLINE and not running another test). Start more workers or ask for fewer.";
    }

    static String cpus(BigDecimal cpus) {
        return cpus.toPlainString() + (cpus.compareTo(BigDecimal.ONE) == 0 ? " CPU" : " CPUs");
    }

    /**
     * A target URL that cannot be used (user info, fragment, another scheme, no host) is refused like a host
     * that is not verified, and audited the same way: such URLs are typical attempts to get round the host
     * check (DEF-09, testing/execution/defects.md; NFR-06 "audit log of every start/rejection").
     */
    private TargetUrl parseTarget(String raw, User user) {
        try {
            return TargetUrl.parse(raw);
        } catch (ApiException e) {
            String url = raw == null ? "" : raw.strip();
            refused(user, "invalid_target", Map.of(
                    "targetUrl", url.length() > MAX_AUDITED_URL ? url.substring(0, MAX_AUDITED_URL) + "..." : url,
                    "error", e.fieldErrors().getOrDefault(TargetUrl.FIELD, e.getMessage())));
            throw e;
        }
    }

    /**
     * The verified target of the run's host (US-21): exactly this host, no parent domain, no other port
     * rule. Held with a share lock until the run is saved, so it cannot be deleted in between. An unknown
     * or not yet verified host is refused and audited, with what to do next.
     */
    private Target verifiedTarget(String host, User user) {
        Target found = targets.holdLiveTarget(host).orElse(null);
        if (found == null) {
            refused(user, "host_unknown", Map.of("host", host));
            throw ApiException.badRequest(
                    TargetUrl.FIELD,
                    "host '" + host + "' is not a verified target. Add it on the Targets page, publish its token as "
                            + "a file or DNS record to prove you control it, verify it, then start the run again.");
        }
        if (!found.isVerified()) {
            refused(user, "host_not_verified", Map.of("host", host, "target", found.getId()));
            throw ApiException.badRequest(
                    TargetUrl.FIELD,
                    "host '" + host + "' is added (target " + found.getId() + ") but not verified yet. Publish its "
                            + "token as a file or DNS record and verify it on the Targets page.");
        }
        return found;
    }

    /** Longest target URL kept in an audit entry (a request may send up to 2 048 characters). */
    static final int MAX_AUDITED_URL = 200;

    private void refused(User user, String reason, Map<String, ?> facts) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("reason", reason);
        details.putAll(new TreeMap<>(facts));
        audit.recordRefusal("run.refused", user.getLogin(), details);
    }

    /** "30 min", "1 h 5 min", "45 s": how the limits read in messages. */
    static String human(int seconds) {
        int h = seconds / 3600;
        int m = seconds % 3600 / 60;
        int s = seconds % 60;
        StringBuilder text = new StringBuilder();
        if (h > 0) {
            text.append(h).append(" h");
        }
        if (m > 0) {
            text.append(text.isEmpty() ? "" : " ").append(m).append(" min");
        }
        if (s > 0 || text.isEmpty()) {
            text.append(text.isEmpty() ? "" : " ").append(s).append(" s");
        }
        return text.toString();
    }

    private static String atLeastOnePerWorker(int workers) {
        return "must be at least the number of workers (" + workers + "), so every worker gets a VU";
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }
}
