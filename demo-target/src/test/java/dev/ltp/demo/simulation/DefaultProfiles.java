package dev.ltp.demo.simulation;

import dev.ltp.demo.simulation.DemoTargetProperties.Endpoints;
import dev.ltp.demo.simulation.DemoTargetProperties.LogNormal;
import dev.ltp.demo.simulation.DemoTargetProperties.Profile;
import dev.ltp.demo.simulation.DemoTargetProperties.Tail;

/** The defaults of {@code application.yml}, for unit tests; {@code DemoTargetApiTests} checks they match. */
public final class DefaultProfiles {

    private DefaultProfiles() {}

    public static DemoTargetProperties properties() {
        return properties(1.0, 0.0);
    }

    public static DemoTargetProperties properties(double latencyFactor, double errorRate) {
        return new DemoTargetProperties(
                "test-admin-token",
                latencyFactor,
                errorRate,
                new Tail(new LogNormal(300, 0.3)),
                new Endpoints(
                        new Profile(new LogNormal(15, 0.3), 0.01),
                        new Profile(new LogNormal(40, 0.35), 0.02),
                        new Profile(new LogNormal(30, 0.35), 0.02),
                        new Profile(new LogNormal(120, 0.4), 0.05)));
    }
}
