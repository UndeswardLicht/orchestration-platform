package dev.ltp.common.logging;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.MDC;

/** Correlation IDs: which caller IDs are kept, and that scopes and threads keep the logging context right. */
class CorrelationTest {

    @AfterEach
    void clearContext() {
        MDC.clear();
    }

    @ParameterizedTest
    @ValueSource(strings = {"4f6c1b2e-0d1a-4c9e-9a51-2f0e3c7d8b61", "ci-run_42.step-3", "a"})
    void keepsSafeCallerIds(String id) {
        assertThat(Correlation.isAccepted(id)).isTrue();
        assertThat(Correlation.acceptOrNew(id)).isEqualTo(id);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"has space", "line\nbreak", "quote\"", "{\"json\":1}", "ünïcode"})
    void replacesMissingOrUnsafeIds(String id) {
        String accepted = Correlation.acceptOrNew(id);

        assertThat(accepted).isNotEqualTo(id);
        assertThat(UUID.fromString(accepted)).isNotNull();
    }

    @Test
    void acceptsAtMostTheMaximumLength() {
        assertThat(Correlation.isAccepted("x".repeat(Correlation.MAX_LENGTH))).isTrue();
        assertThat(Correlation.isAccepted("x".repeat(Correlation.MAX_LENGTH + 1))).isFalse();
    }

    @Test
    void newIdsDiffer() {
        assertThat(Correlation.newId()).isNotEqualTo(Correlation.newId());
    }

    @Test
    void scopeSetsAndRestoresTheId() {
        assertThat(Correlation.current()).isNull();

        try (Correlation.Scope outer = Correlation.begin("outer")) {
            assertThat(Correlation.current()).isEqualTo("outer");
            try (Correlation.Scope inner = Correlation.begin()) {
                assertThat(Correlation.current()).isNotNull().isNotEqualTo("outer");
            }
            assertThat(Correlation.current()).isEqualTo("outer");
            assertThat(Correlation.currentOrNew()).isEqualTo("outer");
        }

        assertThat(Correlation.current()).isNull();
    }

    @Test
    void currentOrNewOutsideAnyWorkDoesNotKeepTheNewId() {
        String id = Correlation.currentOrNew();

        assertThat(id).isNotBlank();
        assertThat(Correlation.current()).isNull();
    }

    @Test
    void putKeepsOtherValuesUntilClosed() {
        try (Correlation.Scope run = Correlation.put(Correlation.RUN_ID, 7L)) {
            assertThat(MDC.get(Correlation.RUN_ID)).isEqualTo("7");
            try (Correlation.Scope again = Correlation.put(Correlation.RUN_ID, 8L)) {
                assertThat(MDC.get(Correlation.RUN_ID)).isEqualTo("8");
            }
            assertThat(MDC.get(Correlation.RUN_ID)).isEqualTo("7");
        }
        assertThat(MDC.get(Correlation.RUN_ID)).isNull();
    }

    @Test
    void isolatedScopeRemovesEverythingTheWorkAdded() {
        try (Correlation.Scope outer = Correlation.put(Correlation.WORKER_ID, 2L)) {
            try (Correlation.Scope request = Correlation.isolated("request-1")) {
                Correlation.put(Correlation.SEGMENT_ID, 9L); // never closed by the code that added it
                assertThat(Correlation.current()).isEqualTo("request-1");
            }
            assertThat(Correlation.current()).isNull();
            assertThat(MDC.get(Correlation.SEGMENT_ID)).isNull();
            assertThat(MDC.get(Correlation.WORKER_ID)).isEqualTo("2");
        }
    }

    @Test
    void inheritingRunsTheTaskWithTheCallersContext() throws InterruptedException {
        AtomicReference<String> seenId = new AtomicReference<>();
        AtomicReference<String> seenSegment = new AtomicReference<>();
        Runnable task;
        try (Correlation.Scope id = Correlation.begin("heartbeat-1");
                Correlation.Scope segment = Correlation.put(Correlation.SEGMENT_ID, 3L)) {
            task = Correlation.inheriting(() -> {
                seenId.set(Correlation.current());
                seenSegment.set(MDC.get(Correlation.SEGMENT_ID));
            });
        }

        Thread thread = Thread.ofVirtual().start(task);
        thread.join();

        assertThat(seenId).hasValue("heartbeat-1");
        assertThat(seenSegment).hasValue("3");
    }

    @Test
    void inheritingRestoresTheRunningThreadsOwnContext() {
        Runnable task = Correlation.inheriting(() -> assertThat(Correlation.current()).isNull());

        try (Correlation.Scope own = Correlation.begin("own")) {
            task.run();
            assertThat(Correlation.current()).isEqualTo("own");
        }
    }
}
