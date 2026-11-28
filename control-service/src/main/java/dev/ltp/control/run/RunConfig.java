package dev.ltp.control.run;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/** Run settings ({@code ltp.runs.*}). The watchdog's schedule is enabled by the worker configuration. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(RunProperties.class)
class RunConfig {}
