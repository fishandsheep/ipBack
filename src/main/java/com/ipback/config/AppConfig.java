package com.ipback.config;

import com.ipback.core.ForwardingHeaderMode;
import com.ipback.core.TrustedProxies;
import com.ipback.ratelimit.RateLimiter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;

@Configuration
@EnableConfigurationProperties(AppProperties.class)
public class AppConfig {

    private static final Logger log = LoggerFactory.getLogger(AppConfig.class);

    @Bean
    public Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    public TrustedProxies trustedProxies(AppProperties props) {
        return TrustedProxies.parse(props.trustedProxies());
    }

    @Bean
    public ForwardingHeaderMode forwardingHeaderMode(AppProperties props, TrustedProxies trusted) {
        if (props.rateLimitPerMinute() < 0) {
            throw new IllegalArgumentException(
                    "Invalid rate-limit-per-minute: " + props.rateLimitPerMinute() + " (must be >= 0)");
        }
        ForwardingHeaderMode mode = ForwardingHeaderMode.parse(props.forwardingHeader());
        String cors = (props.corsAllowedOrigins() == null || props.corsAllowedOrigins().isBlank())
                ? "disabled" : props.corsAllowedOrigins().trim();
        log.info("ipback started: name={}, trusted-proxies={}, forwarding-header={}, rate-limit={}, cors={}",
                props.name(),
                trusted.describe(),
                mode.name().toLowerCase(),
                props.rateLimitPerMinute() > 0 ? props.rateLimitPerMinute() + "/min" : "disabled",
                cors);
        return mode;
    }

    @Bean
    public RateLimiter rateLimiter(AppProperties props, Clock clock) {
        return new RateLimiter(props.rateLimitPerMinute(), clock);
    }
}
