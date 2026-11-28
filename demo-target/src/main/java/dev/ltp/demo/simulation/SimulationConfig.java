package dev.ltp.demo.simulation;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(DemoTargetProperties.class)
class SimulationConfig {

    @Bean
    LatencyModel latencyModel(DemoTargetProperties properties) {
        return new LatencyModel(properties);
    }

    @Bean
    Knobs knobs(DemoTargetProperties properties) {
        return new Knobs(properties);
    }

    @Bean
    SimulatedWork.Sleeper sleeper() {
        return Thread::sleep;
    }

    @Bean
    SimulatedWork simulatedWork(LatencyModel model, Knobs knobs, SimulatedWork.Sleeper sleeper) {
        return new SimulatedWork(model, knobs, sleeper);
    }
}
