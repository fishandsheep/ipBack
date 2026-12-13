package com.ipback.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 应用配置（构造器绑定，值来自 application.properties，环境变量可覆盖）。
 *
 * @param name               实例名（APP_NAME），用于观察负载均衡
 * @param trustedProxies     信任的代理网段：none / private / 逗号分隔 CIDR（TRUSTED_PROXIES）
 * @param forwardingHeader   转发头优先策略：auto / xff / forwarded（FORWARDING_HEADER）
 * @param rateLimitPerMinute 每客户端 IP 每分钟请求上限，0 = 关闭（RATE_LIMIT_PER_MINUTE）
 * @param corsAllowedOrigins 允许的跨域来源：留空关闭（默认安全）/ * / 逗号分隔精确源（CORS_ALLOWED_ORIGINS）
 */
@ConfigurationProperties(prefix = "app")
public record AppProperties(
        String name,
        String trustedProxies,
        String forwardingHeader,
        int rateLimitPerMinute,
        String corsAllowedOrigins) {
}
