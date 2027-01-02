package dev.ltp.worker.registration;

import java.time.Duration;

/**
 * How long a worker keeps trying to deliver what it still holds once k6 has ended: the last seconds of metrics
 * and the end of the segment (DEF-17). Every restart of the Control Service takes 10 to 20 s, and the Control
 * Service waits two minutes after a run's planned end ({@code ltp.run.finish-grace}) before it fails the run, so
 * the worker tries as long. The pauses are 1, 2, 4, 5, 5, ... s.
 *
 * @param giveUpAfter no further try starts later than this after the first one failed
 * @param maxPause the longest pause between two tries
 */
public record Patience(Duration giveUpAfter, Duration maxPause) {

    public static final Patience DEFAULT = new Patience(Duration.ofMinutes(2), Duration.ofSeconds(5));

    /** Tries once and never again (tests). */
    public static final Patience NONE = new Patience(Duration.ZERO, Duration.ZERO);

    /** One delivery: counts its failed tries and waits between them. */
    public final class Tries {

        private final long start = System.nanoTime();
        private int failed;

        /**
         * Call it after a failed try: waits, then says whether to try again.
         *
         * @return {@code false} if the time is up or the thread was interrupted (the flag is then set again)
         */
        public boolean again() {
            Duration pause = Duration.ofSeconds(1L << Math.min(failed++, 10));
            if (pause.compareTo(maxPause) > 0) {
                pause = maxPause;
            }
            long elapsed = System.nanoTime() - start;
            if (elapsed + pause.toNanos() > giveUpAfter.toNanos()) {
                return false;
            }
            try {
                Thread.sleep(pause);
                return true;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
    }

    public Tries tries() {
        return new Tries();
    }
}
