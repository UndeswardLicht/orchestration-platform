package dev.ltp.control.run;

import dev.ltp.common.segment.SegmentMath;
import dev.ltp.control.auth.User;
import dev.ltp.control.auth.UserRepository;
import dev.ltp.control.config.ApiException;
import dev.ltp.control.scenario.ScenarioRepository;
import dev.ltp.control.scenario.ScenarioVersion;
import dev.ltp.control.scenario.ScenarioVersionRepository;
import dev.ltp.control.worker.Worker;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Configures and starts runs (US-03) and reads them back. Starting checks everything before anything is
 * saved: scenario version, target URL and allowed host (decision D1), load profile, and enough free
 * workers (decision D2: too few is a 409, never a queue). Then it saves the run as QUEUED with one
 * segment per worker; {@link RunCoordinator} takes it from there.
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
    private final FreeWorkers freeWorkers;
    private final ScenarioRepository scenarios;
    private final ScenarioVersionRepository versions;
    private final UserRepository users;
    private final RunProperties properties;
    private final Clock clock;

    RunService(
            RunRepository runs,
            RunSegmentRepository segments,
            FreeWorkers freeWorkers,
            ScenarioRepository scenarios,
            ScenarioVersionRepository versions,
            UserRepository users,
            RunProperties properties,
            Clock clock) {
        this.runs = runs;
        this.segments = segments;
        this.freeWorkers = freeWorkers;
        this.scenarios = scenarios;
        this.versions = versions;
        this.users = users;
        this.properties = properties;
        this.clock = clock;
    }

    @Transactional
    public RunStarted start(StartRun request, long userId, RunSource source) {
        ScenarioVersion version = version(request.scenarioId(), request.scenarioVersion());
        TargetUrl target = TargetUrl.parse(request.targetUrl());
        if (!properties.isAllowed(target.host())) {
            throw ApiException.badRequest(
                    TargetUrl.FIELD,
                    "host '" + target.host() + "' may not be load-tested. Allowed for now: "
                            + allowedHostsText() + ". An administrator can add hosts (LTP_RUN_ALLOWED_HOSTS).");
        }
        checkProfile(request.profile(), request.workers());
        // US-22 checks the administrator's limits (max RPS, max duration) here, before anything is saved

        List<Worker> workers = freeWorkers.lock(request.workers());
        if (workers.size() < request.workers()) {
            long free = freeWorkers.count();
            throw ApiException.conflict(request.workers() + (request.workers() == 1 ? " worker was" : " workers were")
                    + " requested, but only " + free + (free == 1 ? " is" : " are")
                    + " free (ONLINE and not running another test). Start more workers or ask for fewer.");
        }

        User user = users.findById(userId)
                .orElseThrow(() -> ApiException.unauthorized("Your account no longer exists. Sign in again."));
        Instant now = now();
        Run run = new Run(version, target, request.profile(), request.durationSec(), request.workers(), user, source, now);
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
        return new RunStarted(run.getId(), run.getStatus());
    }

    @Transactional(readOnly = true)
    public RunPage list(RunStatus status, int page, int size) {
        if (page < 0) {
            throw ApiException.badRequest("page", "must be at least 0");
        }
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw ApiException.badRequest("size", "must be between 1 and " + MAX_PAGE_SIZE);
        }
        Page<Run> found = runs.findPage(status, PageRequest.of(page, size));
        return new RunPage(found.map(RunSummary::of).getContent(), page, size, found.getTotalElements());
    }

    @Transactional(readOnly = true)
    public RunDetails get(long id) {
        Run run = runs.findDetailsById(id).orElseThrow(() -> ApiException.notFound("No run with id " + id));
        return RunDetails.of(run, segments.findByRunId(id));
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

    private static String atLeastOnePerWorker(int workers) {
        return "must be at least the number of workers (" + workers + "), so every worker gets a VU";
    }

    private String allowedHostsText() {
        return properties.allowedHosts().isEmpty() ? "none" : String.join(", ", properties.allowedHosts());
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }
}
