package dev.ltp.control.run;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * The generated k6 entry module (decision D4). Its behaviour in k6 2.4.0 was checked by hand (see
 * {@link K6Entry}); these tests pin the generated text.
 */
class K6EntryTest {

    @Test
    void constantVusReexportsTheScriptAndSetsOneScenario() {
        String entry = K6Entry.generate(new LoadProfile.ConstantVus(200), 120);

        assertThat(entry)
                .contains("import * as script from './script.js';")
                .contains("export * from './script.js';")
                .contains("export { default } from './script.js';")
                .contains("const { vus, duration, iterations, stages, scenarios, ...scriptOptions } = script.options ?? {};")
                .contains("scenarios: { ltp: { executor: 'constant-vus', vus: 200, duration: '120s', gracefulStop: '30s' } }");
    }

    @Test
    void arrivalRateUsesIterationsPerSecondAndTheVuPool() {
        String entry = K6Entry.generate(new LoadProfile.ConstantArrivalRate(400, 100, 250), 60);

        assertThat(entry).contains("{ executor: 'constant-arrival-rate', rate: 400, timeUnit: '1s', duration: '60s', "
                + "gracefulStop: '30s', preAllocatedVUs: 100, maxVUs: 250 }");
    }

    @Test
    void maxVusDefaultsToThePreAllocatedVus() {
        assertThat(K6Entry.generate(new LoadProfile.ConstantArrivalRate(10, 5, null), 1))
                .contains("preAllocatedVUs: 5, maxVUs: 5");
    }
}
