package dev.ltp.common.logging;

import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.MDC;

/**
 * Correlation IDs: one ID for everything that happens because of one request, in every service it
 * reaches, so the log lines of a request can be found together (backend/logging.md).
 *
 * <ul>
 *   <li>The Control Service takes the ID from the {@value #HEADER} request header, or makes a new one,
 *       keeps it in the logging context (MDC key {@value #MDC_KEY}) while the request runs, and returns it
 *       in the same response header and in every error body.
 *   <li>A worker starts a new ID for each unit of its own work (registration, one heartbeat) and sends
 *       it with every call it makes to the Control Service. Work a heartbeat answer starts (a segment of a
 *       run) keeps that heartbeat's ID: the script download, the metrics and the end report of the
 *       segment carry it too.
 * </ul>
 *
 * <p>JSON logs (Elastic Common Schema) show every MDC key as a field of the log line, so the ID, and
 * {@value #RUN_ID}, {@value #SEGMENT_ID} and {@value #WORKER_ID} where they are known, can be searched
 * for in the logs of both services.
 */
public final class Correlation {

    /** HTTP header that carries the ID in requests and responses. */
    public static final String HEADER = "X-Correlation-Id";

    /** MDC key of the ID; also the name of the field in JSON log lines and error bodies. */
    public static final String MDC_KEY = "correlationId";

    /** MDC key of the run a log line is about. */
    public static final String RUN_ID = "runId";

    /** MDC key of the run segment a log line is about. */
    public static final String SEGMENT_ID = "segmentId";

    /** MDC key of the worker a log line is about. */
    public static final String WORKER_ID = "workerId";

    /** Longest ID accepted from a caller; a UUID has 36 characters. */
    public static final int MAX_LENGTH = 64;

    /**
     * IDs accepted from a caller: letters, digits, {@code . _ -}. Anything else (spaces, line breaks,
     * quotes) could forge or break log lines, so such a header is replaced by a new ID.
     */
    private static final Pattern ACCEPTED = Pattern.compile("[A-Za-z0-9._-]{1," + MAX_LENGTH + "}");

    private Correlation() {}

    /** A new random ID (UUID). */
    public static String newId() {
        return UUID.randomUUID().toString();
    }

    /** {@code incoming} if it is a safe ID ({@link #isAccepted}), otherwise a new one. */
    public static String acceptOrNew(String incoming) {
        return isAccepted(incoming) ? incoming : newId();
    }

    /** Whether a caller's ID can be used as it is: 1 to {@value #MAX_LENGTH} of {@code A-Z a-z 0-9 . _ -}. */
    public static boolean isAccepted(String id) {
        return id != null && ACCEPTED.matcher(id).matches();
    }

    /** The ID of the work this thread does now, or {@code null} outside any. */
    public static String current() {
        return MDC.get(MDC_KEY);
    }

    /** The ID of the current work, or a new one if this thread does none (the new one is not kept). */
    public static String currentOrNew() {
        String current = current();
        return current != null ? current : newId();
    }

    /** Starts a new unit of work with a new ID; closing the scope restores the previous ID. */
    public static Scope begin() {
        return begin(newId());
    }

    /** Starts a unit of work with this ID; closing the scope restores the previous ID. */
    public static Scope begin(String id) {
        return put(MDC_KEY, id);
    }

    /**
     * Starts a unit of work with this ID, like {@link #begin(String)}, but closing the scope restores the
     * whole logging context: values the work added with {@link #put} without closing them go too. For a
     * request filter, which cannot know what the code below it added.
     */
    public static Scope isolated(String id) {
        Map<String, String> before = MDC.getCopyOfContextMap();
        MDC.put(MDC_KEY, id);
        return () -> setContext(before);
    }

    /**
     * Puts one value into the logging context ({@link #RUN_ID}, {@link #SEGMENT_ID}, …) until the scope
     * is closed; then the key has its previous value again, or none.
     */
    public static Scope put(String key, Object value) {
        String previous = MDC.get(key);
        MDC.put(key, String.valueOf(value));
        return () -> {
            if (previous == null) {
                MDC.remove(key);
            } else {
                MDC.put(key, previous);
            }
        };
    }

    /**
     * Wraps a task for another thread so it runs with the logging context of the thread that calls
     * this method (its correlation ID, run and segment). The other thread's own context is restored
     * afterwards.
     */
    public static Runnable inheriting(Runnable task) {
        Map<String, String> context = MDC.getCopyOfContextMap();
        return () -> {
            Map<String, String> previous = MDC.getCopyOfContextMap();
            setContext(context);
            try {
                task.run();
            } finally {
                setContext(previous);
            }
        };
    }

    private static void setContext(Map<String, String> context) {
        if (context == null) {
            MDC.clear();
        } else {
            MDC.setContextMap(context);
        }
    }

    /** A value in the logging context; {@link #close} removes it again. Never throws. */
    @FunctionalInterface
    public interface Scope extends AutoCloseable {
        @Override
        void close();
    }
}
