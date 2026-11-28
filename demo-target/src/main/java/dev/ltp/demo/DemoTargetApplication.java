package dev.ltp.demo;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Demo Target — the only host experiments are run against.
 *
 * <p>A small shop API whose response times follow a configurable log-normal distribution with a slow
 * tail, a configurable error rate, and admin endpoints that inject +X % latency (KPI-1) or errors while
 * it runs (T-04). The ownership file for target verification follows with US-21.
 */
@SpringBootApplication
public class DemoTargetApplication {

    public static void main(String[] args) {
        SpringApplication.run(DemoTargetApplication.class, args);
    }
}
