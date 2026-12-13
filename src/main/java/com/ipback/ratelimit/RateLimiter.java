package com.ipback.ratelimit;

import java.time.Clock;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 每客户端 IP 的固定窗口限流（每分钟 N 次）。
 *
 * <p>选择固定窗口而非令牌桶：状态只有一个「分钟号 + 计数」二元组，
 * 内存 O(活跃 IP 数)、CPU O(1)，对无状态的 IP 查询服务足够。
 * 边界处允许约 2 倍突发（跨窗口各计一次），文档已注明。</p>
 *
 * <p>内存有硬上界：超过桶数阈值时清掉非当分钟的桶；当分钟活跃桶仍超限
 * （超大 IP 规模攻击）时，新键合并进共享的溢出桶 —— 攻击者新增地址
 * 共享同一个被限的桶，存量正常用户不受影响。</p>
 */
public final class RateLimiter {

    /** 触发清理的桶数上限（每桶约 40 字节，最坏 ~0.5MB）。 */
    private static final int MAX_BUCKETS = 12_000;

    /** 攻击溢出时所有新客户端合并进当分钟的这一个桶（内存有界）。 */
    private static final String OVERFLOW_KEY = "overflow:";

    private final int limitPerMinute;
    private final Clock clock;
    private final ConcurrentHashMap<String, Bucket> buckets = new ConcurrentHashMap<>();

    private static final class Bucket {
        final long minute;
        final AtomicInteger count = new AtomicInteger();

        Bucket(long minute) {
            this.minute = minute;
        }
    }

    public RateLimiter(int limitPerMinute, Clock clock) {
        this.limitPerMinute = limitPerMinute;
        this.clock = clock;
    }

    public boolean enabled() {
        return limitPerMinute > 0;
    }

    public int limit() {
        return limitPerMinute;
    }

    /**
     * 记一次请求并判断是否放行。
     *
     * <p>内存有硬上界：已有当分钟桶的键直接复用（攻击期间存量用户不受影响）；
     * 新键在桶表超过 {@value #MAX_BUCKETS} 时先清非当分钟的桶，若当分钟活跃桶
     * 仍超限（超大 IP 规模攻击），合并进当分钟的「溢出桶」共享额度 ——
     * 攻击者的新增地址共享同一个被限的桶，内存恒定。</p>
     *
     * @return 决定：allowed + 剩余额度（最后一个名额时 remaining 为 0；被拒时 allowed=false）
     */
    public Decision tryAcquire(String clientIp) {
        if (!enabled()) {
            return new Decision(true, Integer.MAX_VALUE);
        }
        long minute = clock.instant().getEpochSecond() / 60;
        Bucket existing = buckets.get(clientIp);
        if (existing == null || existing.minute != minute) {
            String key = clientIp;
            if (buckets.size() > MAX_BUCKETS) {
                // 只保留当分钟活跃桶（比旧实现更积极，避免上分钟的桶虚增占用）
                buckets.entrySet().removeIf(e -> e.getValue().minute != minute);
            }
            if (buckets.size() > MAX_BUCKETS) {
                key = OVERFLOW_KEY + minute;
            }
            clientIp = key;
        }
        Bucket bucket = buckets.compute(clientIp, (k, b) ->
                (b == null || b.minute != minute) ? new Bucket(minute) : b);
        int used = bucket.count.incrementAndGet();
        if (used > limitPerMinute) {
            return new Decision(false, 0);
        }
        return new Decision(true, limitPerMinute - used);
    }

    /** 限流决定：是否放行 + 本窗口剩余额度。 */
    public record Decision(boolean allowed, int remaining) {
    }

    /** 距当前窗口结束还有多少秒（Retry-After 用）。 */
    public long retryAfterSeconds() {
        long epochSecond = clock.instant().getEpochSecond();
        return 60 - (epochSecond % 60);
    }

    /** 测试与运维观察用。 */
    public Map<String, Bucket> snapshot() {
        return Map.copyOf(buckets);
    }
}
