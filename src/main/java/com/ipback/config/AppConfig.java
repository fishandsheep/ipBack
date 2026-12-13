package com.ipback.config;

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
        TrustedProxies trusted = TrustedProxies.parse(props.trustedProxies());
        log.info("ipback 启动：trusted-proxies = {}，rate-limit = {} 次/分钟",
                trusted.describe(), props.rateLimitPerMinute() > 0 ? props.rateLimitPerMinute() : "关闭");
        return trusted;
    }

    @Bean
    public RateLimiter rateLimiter(AppProperties props, Clock clock) {
        return new RateLimiter(props.rateLimitPerMinute(), clock);
    }
}
