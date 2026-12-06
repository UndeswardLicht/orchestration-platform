package dev.ltp.control.live;

import java.time.Instant;
import java.util.Optional;

/**
 * What changed, as it travels on the live bus ({@link LiveBus}): small text payloads such as
 * {@code second:481:1764496815}, {@code run:481} or {@code workers}. A signal names the change; the
 * receiver reads the data itself, so a payload stays far below PostgreSQL's 8 000-byte NOTIFY limit and an
 * instance that missed signals can catch up by reading.
 *
 * @param runId 0 for {@link Kind#WORKERS}
 * @param second epoch second, only for {@link Kind#SECOND} and {@link Kind#SECOND_UPDATED}
 */
public record LiveSignal(Kind kind, long runId, long second) {

    public enum Kind {
        /** A cluster second was written for the first time. */
        SECOND("second"),
        /** A written cluster second was merged again because a late worker row arrived. */
        SECOND_UPDATED("second-updated"),
        /** The run, one of its segments or their workers changed (status, reassignment, cancel). */
        RUN("run"),
        /** The run's summary was stored (the run has ended). */
        SUMMARY("summary"),
        /** A worker registered, went ONLINE, BUSY, LOST or OFFLINE. */
        WORKERS("workers");

        final String text;

        Kind(String text) {
            this.text = text;
        }
    }

    public static LiveSignal second(long runId, Instant second) {
        return new LiveSignal(Kind.SECOND, runId, second.getEpochSecond());
    }

    public static LiveSignal secondUpdated(long runId, Instant second) {
        return new LiveSignal(Kind.SECOND_UPDATED, runId, second.getEpochSecond());
    }

    public static LiveSignal run(long runId) {
        return new LiveSignal(Kind.RUN, runId, 0);
    }

    public static LiveSignal summary(long runId) {
        return new LiveSignal(Kind.SUMMARY, runId, 0);
    }

    public static LiveSignal workers() {
        return new LiveSignal(Kind.WORKERS, 0, 0);
    }

    public String encode() {
        return switch (kind) {
            case SECOND, SECOND_UPDATED -> kind.text + ":" + runId + ":" + second;
            case RUN, SUMMARY -> kind.text + ":" + runId;
            case WORKERS -> kind.text;
        };
    }

    /** The signal, or empty for a payload this version does not know (ignored, never fatal). */
    public static Optional<LiveSignal> decode(String payload) {
        if (payload == null) {
            return Optional.empty();
        }
        String[] parts = payload.split(":", -1);
        try {
            for (Kind kind : Kind.values()) {
                if (!kind.text.equals(parts[0])) {
                    continue;
                }
                return switch (kind) {
                    case SECOND, SECOND_UPDATED -> parts.length == 3
                            ? Optional.of(new LiveSignal(kind, positive(parts[1]), positive(parts[2])))
                            : Optional.empty();
                    case RUN, SUMMARY -> parts.length == 2 ? Optional.of(new LiveSignal(kind, positive(parts[1]), 0)) : Optional.empty();
                    case WORKERS -> parts.length == 1 ? Optional.of(workers()) : Optional.empty();
                };
            }
            return Optional.empty();
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }

    private static long positive(String text) {
        long value = Long.parseLong(text);
        if (value <= 0) {
            throw new NumberFormatException("not positive: " + text);
        }
        return value;
    }
}
