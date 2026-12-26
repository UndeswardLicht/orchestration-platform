package dev.ltp.worker.runner;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.async.ResultCallback;
import com.github.dockerjava.api.command.InspectContainerResponse;
import com.github.dockerjava.api.exception.ConflictException;
import com.github.dockerjava.api.exception.NotFoundException;
import com.github.dockerjava.api.exception.NotModifiedException;
import com.github.dockerjava.api.model.Capability;
import com.github.dockerjava.api.model.Container;
import com.github.dockerjava.api.model.Frame;
import com.github.dockerjava.api.model.HostConfig;
import com.github.dockerjava.api.model.Mount;
import com.github.dockerjava.api.model.MountType;
import dev.ltp.common.protocol.WorkerProtocol.Assign;
import dev.ltp.worker.config.WorkerProperties;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.GZIPOutputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Starts k6 for one segment in a resource-limited, isolated container (US-08, NFR-05, risk R5).
 *
 * <p>Isolation: CPU and memory limits (swap = memory) from the assignment, i.e. the administrator's
 * setting when the run started (the worker's own configuration only for an assignment without them), PID
 * limit, read-only root filesystem with a small {@code /tmp} tmpfs, all capabilities dropped, {@code
 * no-new-privileges}, never privileged, own bridge network (never {@code host}). k6 only ever runs the pinned
 * image's own binary: automatic extension resolution is off ({@link #FIXED_ENV}, DEF-12).
 *
 * <p>Clean-up: every container is removed after its segment ({@link SegmentExecutor}, in {@code finally}).
 * Labels name the worker and the time by which the worker stops k6 at the latest, so leftovers are found
 * even after a crash. Several workers may share one Docker host (the Compose demo), so a worker removes
 * only its own containers at start ({@link #removeOwnLeftovers}); any worker removes containers that are
 * clearly abandoned ({@link #removeStale}).
 *
 * <p>Files: the script and the JSON output live in a per-attempt directory on the shared mount
 * ({@code ioVolume}, see ADR-0007). k6 runs as the owner of that directory, so the worker can read
 * and delete everything k6 writes.
 */
public class K6ContainerRunner implements SegmentRunner {

    public static final String LABEL_MANAGED = "ltp.managed";
    public static final String LABEL_RUN_ID = "ltp.run-id";
    public static final String LABEL_SEGMENT_ID = "ltp.segment-id";
    public static final String LABEL_ATTEMPT = "ltp.attempt";
    /** Name of the worker that started the container. */
    public static final String LABEL_WORKER = "ltp.worker";
    /** Epoch second by which the worker stops k6 at the latest (start + {@link Assign#stopAfterSec}). */
    public static final String LABEL_DEADLINE = "ltp.deadline";

    /** Where the shared mount appears inside k6 containers. */
    static final String CONTAINER_IO_DIR = "/k6-io";

    /**
     * Only the tags the platform uses: about half the JSON output of k6's default tags (ADR-0007). {@code url}
     * tells where each request went, for the egress check (T-06).
     */
    static final String SYSTEM_TAGS = "status,expected_response,url";

    /**
     * Environment the worker always sets, over anything in the assignment. {@code
     * K6_AUTO_EXTENSION_RESOLUTION=false}: a script that imports a {@code k6/x/...} extension would otherwise
     * make k6 ask Grafana's build service for a custom binary, download it and run it (DEF-12, found in the
     * exploratory session ES-02). Such modules (Redis, TCP, ...) open connections that the egress check cannot
     * see. With it off, k6 makes no network call and stops with "unknown modules".
     */
    static final Map<String, String> FIXED_ENV = Map.of("K6_AUTO_EXTENSION_RESOLUTION", "false");

    /** The scenario script; a generated entry module imports it as {@code ./script.js}. */
    static final String SCRIPT_FILE = "script.js";

    /** The generated entry module that sets the run's load profile (Control's {@code K6Entry}). */
    static final String ENTRY_FILE = "entry.js";

    static final long PIDS_LIMIT = 256;
    static final Duration POLL_INTERVAL = Duration.ofMillis(250);

    /** How much of k6's log is read for its errors ({@link #errorLines}): the end, whatever its size. */
    static final int LOG_LINES = 1000;
    static final int LOG_BYTES = 1024 * 1024;
    static final Duration LOG_TIMEOUT = Duration.ofSeconds(5);

    private static final Logger log = LoggerFactory.getLogger(K6ContainerRunner.class);
    private static final Pattern WINDOWS_PATH = Pattern.compile("^[A-Za-z]:[\\\\/].*");

    private final DockerClient docker;
    private final String workerName;
    private final String image;
    private final String ioSource;
    private final Path ioDir;
    private final String network;
    private final long nanoCpus;
    private final long memoryBytes;
    /** Experiment mode (T-09): where k6 outputs are kept gzipped; {@code null} = off. */
    private final Path rawArchiveDir;

    public K6ContainerRunner(DockerClient docker, WorkerProperties properties) {
        this(
                docker,
                properties.name(),
                properties.k6Image(),
                properties.ioVolume(),
                Path.of(properties.ioDir()),
                properties.k6Network(),
                properties.k6Cpus(),
                properties.k6MemoryMb(),
                properties.rawArchiveDir() == null || properties.rawArchiveDir().isBlank()
                        ? null
                        : Path.of(properties.rawArchiveDir()));
    }

    public K6ContainerRunner(
            DockerClient docker,
            String workerName,
            String image,
            String ioSource,
            Path ioDir,
            String network,
            double cpus,
            long memoryMb) {
        this(docker, workerName, image, ioSource, ioDir, network, cpus, memoryMb, null);
    }

    public K6ContainerRunner(
            DockerClient docker,
            String workerName,
            String image,
            String ioSource,
            Path ioDir,
            String network,
            double cpus,
            long memoryMb,
            Path rawArchiveDir) {
        this.docker = docker;
        this.workerName = workerName;
        this.image = image;
        this.ioSource = ioSource;
        this.ioDir = ioDir;
        this.network = network;
        this.nanoCpus = Math.round(cpus * 1_000_000_000L);
        this.memoryBytes = memoryMb * 1024 * 1024;
        this.rawArchiveDir = rawArchiveDir;
    }

    /**
     * Writes the script (and the generated entry module, if the assignment has one), then creates and
     * starts the k6 container.
     */
    @Override
    public K6Segment start(Assign assign, String script) {
        String relative = "run-%d/seg-%d-a%d".formatted(assign.runId(), assign.segmentId(), assign.attempt());
        Path dir = ioDir.resolve(relative);
        String containerDir = CONTAINER_IO_DIR + "/" + relative;
        try {
            createAttemptDir(dir);
            Files.writeString(dir.resolve(SCRIPT_FILE), script);
            if (assign.entryScript() != null) {
                Files.writeString(dir.resolve(ENTRY_FILE), assign.entryScript());
            }
            prepare();

            long cpus = assign.k6Cpus() > 0 ? Math.round(assign.k6Cpus() * 1_000_000_000L) : nanoCpus;
            long memory = assign.k6MemoryMb() > 0 ? assign.k6MemoryMb() * 1024L * 1024 : memoryBytes;
            long deadline = Instant.now().plus(SegmentExecutor.latestStop(assign)).getEpochSecond();
            HostConfig hostConfig =
                    HostConfig.newHostConfig()
                            .withNanoCPUs(cpus)
                            .withMemory(memory)
                            .withMemorySwap(memory)
                            .withPidsLimit(PIDS_LIMIT)
                            .withReadonlyRootfs(true)
                            .withTmpFs(Map.of("/tmp", "rw,noexec,nosuid,size=64m"))
                            .withCapDrop(Capability.ALL)
                            .withSecurityOpts(List.of("no-new-privileges"))
                            .withPrivileged(false)
                            .withNetworkMode(network)
                            .withMounts(List.of(mount()));

            String name = "ltp-k6-r%d-s%d-a%d".formatted(assign.runId(), assign.segmentId(), assign.attempt());
            var create =
                    docker.createContainerCmd(image)
                            .withName(name)
                            .withCmd(command(assign, containerDir))
                            .withEnv(environment(assign))
                            .withLabels(
                                    Map.of(
                                            LABEL_MANAGED, "true",
                                            LABEL_WORKER, workerName,
                                            LABEL_RUN_ID, Long.toString(assign.runId()),
                                            LABEL_SEGMENT_ID, Long.toString(assign.segmentId()),
                                            LABEL_ATTEMPT, Integer.toString(assign.attempt()),
                                            LABEL_DEADLINE, Long.toString(deadline)))
                            .withHostConfig(hostConfig);
            ownerOf(dir).ifPresent(create::withUser);
            String containerId;
            try {
                containerId = create.exec().getId();
            } catch (ConflictException e) {
                // The name is this attempt's own: a create sent again after a lost answer already made it (DEF-01)
                containerId = docker.inspectContainerCmd(name).exec().getId();
            }
            try {
                docker.startContainerCmd(containerId).exec();
            } catch (NotModifiedException e) {
                // already started by a start sent again after a lost answer (DEF-01)
            }
            log.info("Started k6 container {} for run {} segment {} ({}) with {} CPUs and {} MB",
                    containerId, assign.runId(), assign.segmentId(), assign.segment(), cpus / 1e9, memory / (1024 * 1024));
            return new K6Segment(assign.runId(), assign.segmentId(), assign.attempt(), containerId, dir, dir.resolve("out.json"));
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot prepare " + dir, e);
        }
    }

    /**
     * k6 arguments: CLI flags from Control override the script's options (checked in SPIKE-1). k6 runs the
     * entry module when there is one, else the script itself.
     */
    static List<String> command(Assign assign, String containerDir) {
        List<String> cmd = new ArrayList<>();
        cmd.add("run");
        cmd.add("--quiet");
        cmd.add("--execution-segment");
        cmd.add(assign.segment());
        cmd.add("--execution-segment-sequence");
        cmd.add(assign.sequence());
        cmd.add("--system-tags");
        cmd.add(SYSTEM_TAGS);
        cmd.add("--out");
        cmd.add("json=" + containerDir + "/out.json");
        cmd.addAll(assign.k6Args());
        cmd.add(containerDir + "/" + (assign.entryScript() != null ? ENTRY_FILE : SCRIPT_FILE));
        return cmd;
    }

    /**
     * The k6 container's environment as {@code NAME=value}, sorted: the assignment's variables (e.g. {@code
     * BASE_URL}) and {@link #FIXED_ENV}, which wins over a variable of the same name.
     */
    static List<String> environment(Assign assign) {
        Map<String, String> env = new TreeMap<>(assign.env());
        env.putAll(FIXED_ENV);
        return env.entrySet().stream().map(e -> e.getKey() + "=" + e.getValue()).toList();
    }

    public boolean isRunning(K6Segment segment) {
        Boolean running = inspect(segment).getState().getRunning();
        return Boolean.TRUE.equals(running);
    }

    /**
     * Waits up to {@code timeout} for k6 to exit and returns its exit code, or empty if it still runs.
     * Polls the container state, because a single long "wait" call can be cut by the socket proxy or HTTP
     * timeouts.
     */
    @Override
    public OptionalInt awaitExit(K6Segment segment, Duration timeout) throws InterruptedException {
        Instant deadline = Instant.now().plus(timeout);
        while (true) {
            InspectContainerResponse.ContainerState state = inspect(segment).getState();
            if (!Boolean.TRUE.equals(state.getRunning())) {
                Long exitCode = state.getExitCodeLong();
                return OptionalInt.of(exitCode == null ? -1 : exitCode.intValue());
            }
            if (!Instant.now().isBefore(deadline)) {
                return OptionalInt.empty();
            }
            TimeUnit.MILLISECONDS.sleep(POLL_INTERVAL.toMillis());
        }
    }

    /** Stops k6 (SIGTERM, then SIGKILL after {@code grace}); k6 v2 has no pause/stop command (US-04). */
    @Override
    public void stop(K6Segment segment, Duration grace) {
        try {
            docker.stopContainerCmd(segment.containerId()).withTimeout((int) grace.toSeconds()).exec();
        } catch (NotModifiedException | NotFoundException e) {
            // already stopped or removed
        }
    }

    /** Reads the end of k6's log (stderr) and picks its errors ({@link K6ErrorLines}). */
    @Override
    public String errorLines(K6Segment segment) {
        LogEnd end = new LogEnd();
        try (end) {
            docker.logContainerCmd(segment.containerId()).withStdErr(true).withTail(LOG_LINES).exec(end);
            if (!end.awaitCompletion(LOG_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)) {
                log.warn("Reading k6's log of segment {} took over {} s; using what arrived",
                        segment.segmentId(), LOG_TIMEOUT.toSeconds());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (IOException | RuntimeException e) {
            log.warn("Could not read k6's log of segment {}: {}", segment.segmentId(), e.toString());
        }
        return K6ErrorLines.of(end.text());
    }

    /** Keeps the last {@link #LOG_BYTES} of a container's log, at least one frame. */
    private static final class LogEnd extends ResultCallback.Adapter<Frame> {

        private final Deque<byte[]> frames = new ArrayDeque<>();
        private int bytes;

        @Override
        public synchronized void onNext(Frame frame) {
            frames.addLast(frame.getPayload());
            bytes += frame.getPayload().length;
            while (bytes > LOG_BYTES && frames.size() > 1) {
                bytes -= frames.removeFirst().length;
            }
        }

        synchronized String text() {
            ByteArrayOutputStream all = new ByteArrayOutputStream(bytes);
            frames.forEach(all::writeBytes);
            return all.toString(StandardCharsets.UTF_8);
        }
    }

    /**
     * Removes the container and the attempt directory; in experiment mode keeps the k6 output first. Safe
     * to call more than once.
     */
    @Override
    public void remove(K6Segment segment) {
        try {
            docker.removeContainerCmd(segment.containerId()).withForce(true).exec();
        } catch (NotFoundException e) {
            // already removed
        }
        if (rawArchiveDir != null) {
            archiveRawOutput(segment, rawArchiveDir);
        }
        deleteAttemptDir(segment.dir());
    }

    /**
     * Experiment mode (T-09, KPI-2): copies the segment's k6 JSON output gzipped to
     * {@code run-<run>-seg-<segment>-a<attempt>.json.gz} in {@code archiveDir}, the exact reference for
     * percentile checks. Does nothing if there is no output (k6 never started, or already removed); a
     * failure is logged and never stops the clean-up.
     */
    static void archiveRawOutput(K6Segment segment, Path archiveDir) {
        Path output = segment.outputFile();
        if (!Files.isRegularFile(output)) {
            return;
        }
        Path target = archiveDir.resolve("run-%d-seg-%d-a%d.json.gz"
                .formatted(segment.runId(), segment.segmentId(), segment.attempt()));
        try {
            Files.createDirectories(archiveDir);
            try (OutputStream out = new GZIPOutputStream(Files.newOutputStream(target))) {
                Files.copy(output, out);
            }
            log.info("Kept the k6 output of segment {} as {}", segment.segmentId(), target);
        } catch (IOException e) {
            log.warn("Could not keep the k6 output of segment {} in {}: {}", segment.segmentId(), archiveDir, e.toString());
        }
    }

    /**
     * Removes every k6 container this worker started that is still there: left over from a previous run
     * of this worker process (a crash, or a restart while k6 ran). Call it before the first segment.
     * Returns how many were removed.
     */
    public int removeOwnLeftovers() {
        List<Container> own = docker.listContainersCmd()
                .withShowAll(true)
                .withLabelFilter(Map.of(LABEL_MANAGED, "true", LABEL_WORKER, workerName))
                .exec();
        for (Container container : own) {
            log.warn("Removing k6 container {} of run {} left over from an earlier start of this worker",
                    container.getId(), labels(container).get(LABEL_RUN_ID));
            removeContainer(container);
        }
        return own.size();
    }

    /**
     * Removes k6 containers of any worker on this Docker host that are clearly abandoned, so a worker that
     * never comes back leaves nothing behind:
     *
     * <ul>
     *   <li>ended (or never started) more than {@code endedFor} ago: their worker would have removed them
     *       right after reading the exit code;
     *   <li>still running more than {@code overdueBy} after their {@link #LABEL_DEADLINE}: their worker
     *       would have stopped them at the deadline. Without the label (containers from before US-08) the
     *       deadline is the creation plus {@link SegmentExecutor#MAX_SEGMENT_TIME}.
     * </ul>
     *
     * Returns the ids of the removed containers.
     */
    public List<String> removeStale(Instant now, Duration endedFor, Duration overdueBy) {
        List<Container> all = docker.listContainersCmd()
                .withShowAll(true)
                .withLabelFilter(Map.of(LABEL_MANAGED, "true"))
                .exec();
        List<String> removed = new ArrayList<>();
        for (Container container : all) {
            Optional<String> reason = staleReason(container, now, endedFor, overdueBy);
            if (reason.isPresent()) {
                log.warn("Removing k6 container {} of run {} (worker {}): {}", container.getId(),
                        labels(container).get(LABEL_RUN_ID), labels(container).getOrDefault(LABEL_WORKER, "unknown"),
                        reason.get());
                removeContainer(container);
                removed.add(container.getId());
            }
        }
        return removed;
    }

    private Optional<String> staleReason(Container container, Instant now, Duration endedFor, Duration overdueBy) {
        String state = container.getState() == null ? "" : container.getState();
        Instant created = Instant.ofEpochSecond(container.getCreated() == null ? 0 : container.getCreated());
        switch (state) {
            case "running", "restarting", "paused" -> {
                Instant deadline = number(container, LABEL_DEADLINE)
                        .map(Instant::ofEpochSecond)
                        .orElse(created.plus(SegmentExecutor.MAX_SEGMENT_TIME));
                return now.isAfter(deadline.plus(overdueBy))
                        ? Optional.of("still running " + Duration.between(deadline, now).toSeconds() + " s after its deadline")
                        : Optional.empty();
            }
            case "created" -> {
                return now.isAfter(created.plus(endedFor)) ? Optional.of("created but never started") : Optional.empty();
            }
            default -> {
                Instant ended = finishedAt(container).orElse(created);
                return now.isAfter(ended.plus(endedFor))
                        ? Optional.of("ended " + Duration.between(ended, now).toSeconds() + " s ago and was not removed")
                        : Optional.empty();
            }
        }
    }

    /** When the container's k6 ended, as Docker reports it; empty if unknown. */
    private Optional<Instant> finishedAt(Container container) {
        try {
            String finished = docker.inspectContainerCmd(container.getId()).exec().getState().getFinishedAt();
            return finished == null ? Optional.empty() : Optional.of(Instant.parse(finished));
        } catch (RuntimeException e) {
            // gone in the meantime, or a time that does not parse
            return Optional.empty();
        }
    }

    private static Map<String, String> labels(Container container) {
        return container.getLabels() == null ? Map.of() : container.getLabels();
    }

    private static Optional<Long> number(Container container, String label) {
        try {
            String value = labels(container).get(label);
            return value == null ? Optional.empty() : Optional.of(Long.parseLong(value));
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }

    /** Removes the container and, if its labels say which segment it ran, its directory on the shared mount. */
    private void removeContainer(Container container) {
        try {
            docker.removeContainerCmd(container.getId()).withForce(true).exec();
        } catch (NotFoundException e) {
            // removed in the meantime
        }
        Map<String, String> labels = labels(container);
        String run = labels.get(LABEL_RUN_ID);
        String segment = labels.get(LABEL_SEGMENT_ID);
        String attempt = labels.get(LABEL_ATTEMPT);
        if (run != null && segment != null && attempt != null && (run + segment + attempt).matches("[0-9]+")) {
            deleteAttemptDir(ioDir.resolve("run-%s/seg-%s-a%s".formatted(run, segment, attempt)));
        }
    }

    private InspectContainerResponse inspect(K6Segment segment) {
        return docker.inspectContainerCmd(segment.containerId()).exec();
    }

    private Mount mount() {
        MountType type = isHostPath(ioSource) ? MountType.BIND : MountType.VOLUME;
        return new Mount().withType(type).withSource(ioSource).withTarget(CONTAINER_IO_DIR);
    }

    /** An absolute host path means a bind mount (tests); anything else is a named volume (Compose). */
    static boolean isHostPath(String source) {
        return source.startsWith("/") || WINDOWS_PATH.matcher(source).matches();
    }

    /**
     * "uid:gid" of the directory owner, so k6 can write its output there and the worker can delete it.
     * Empty where POSIX owners don't exist (Windows hosts with Docker Desktop, where bind mounts are
     * writable for every user).
     */
    static Optional<String> ownerOf(Path dir) throws IOException {
        try {
            Object uid = Files.getAttribute(dir, "unix:uid");
            Object gid = Files.getAttribute(dir, "unix:gid");
            return Optional.of(uid + ":" + gid);
        } catch (UnsupportedOperationException | IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    /** Pulls the pinned k6 image if Docker does not have it yet, so the first run starts quickly. */
    @Override
    public void prepare() {
        try {
            docker.inspectImageCmd(image).exec();
        } catch (NotFoundException e) {
            int colon = image.lastIndexOf(':');
            boolean hasTag = colon > image.lastIndexOf('/');
            String repository = hasTag ? image.substring(0, colon) : image;
            String tag = hasTag ? image.substring(colon + 1) : "latest";
            log.info("Pulling {}", image);
            try {
                docker.pullImageCmd(repository).withTag(tag).start().awaitCompletion(5, TimeUnit.MINUTES);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted while pulling " + image, ie);
            } catch (RuntimeException notPulled) {
                throw new PlainReasons.K6ImageException(image, notPulled);
            }
        }
    }

    /**
     * Creates {@code run-N/seg-M-aK}. Another worker of the same run may remove an empty {@code run-N} at
     * the same moment ({@link #deleteAttemptDir}), so one more try.
     */
    private static void createAttemptDir(Path dir) throws IOException {
        try {
            Files.createDirectories(dir);
        } catch (java.nio.file.NoSuchFileException e) {
            Files.createDirectories(dir);
        }
    }

    /** Deletes the attempt directory, and its run directory once no other attempt is in it. */
    private void deleteAttemptDir(Path dir) {
        deleteRecursively(dir);
        Path runDir = dir.getParent();
        if (runDir != null && !runDir.equals(ioDir) && runDir.startsWith(ioDir)) {
            try {
                Files.deleteIfExists(runDir);
            } catch (java.nio.file.DirectoryNotEmptyException e) {
                // another segment of the run is still here; its worker deletes it
            } catch (IOException e) {
                log.warn("Could not delete {}: {}", runDir, e.toString());
            }
        }
    }

    private static void deleteRecursively(Path dir) {
        if (!Files.exists(dir)) {
            return;
        }
        try (Stream<Path> paths = Files.walk(dir)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        } catch (IOException e) {
            log.warn("Could not delete {}: {}", dir, e.toString());
        }
    }
}
