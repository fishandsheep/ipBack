package com.ipback.ratelimit;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 每客户端 IP 的无锁 GCRA（Generic Cell Rate Algorithm）平滑限流器。
 *
 * <p>相比固定窗口限流的优势：</p>
 * <ul>
 *   <li><b>无窗口边界 2× 突发</b>：突发上限等于每分钟额度，持续速率严格受限；</li>
 *   <li><b>无锁 O(1) 并发</b>：每个 IP 仅占一个 {@link AtomicLong}（理论到达时间 TAT，8 字节），
 *       通过 CAS 更新，高并发下无锁竞争；</li>
 *   <li><b>精确 Retry-After</b>：被拒时准确告知距下一个可用槽位还需多少秒，无需傻等整分钟；</li>
 *   <li><b>内存硬上界 + 防驱逐风暴</b>：超阈值时单飞清理已完全回满（{@code tat <= now}，零精度损失）的桶；
 *       若活跃 IP 仍超限（超大 IP 泛洪），新增键路由到独立共享溢出桶，存量用户不受影响。</li>
 * </ul>
 */
public final class RateLimiter {

    /** 60 秒窗口（微秒，避免 int 溢出且长期无 long 溢出风险）。 */
    private static final long WINDOW_US = 60_000_000L;

    /** 触发清理与溢出的个体桶数上限（每桶 ~48 字节，最坏 <1MB）。 */
    private static final int MAX_BUCKETS = 12_000;

    private final int limitPerMinute;
    private final long intervalUs;
    private final long burstOffsetUs;
    private final Clock clock;
    private final ConcurrentHashMap<String, AtomicLong> buckets = new ConcurrentHashMap<>();
    private final AtomicLong overflowTat = new AtomicLong(Long.MIN_VALUE);
    private final AtomicBoolean cleaning = new AtomicBoolean(false);

    public RateLimiter(int limitPerMinute, Clock clock) {
        this.limitPerMinute = limitPerMinute;
        this.clock = clock;
        if (limitPerMinute > 0) {
            this.intervalUs = Math.max(1L, WINDOW_US / limitPerMinute);
            this.burstOffsetUs = this.intervalUs * limitPerMinute;
        } else {
            this.intervalUs = 0L;
            this.burstOffsetUs = 0L;
        }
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
     * @param clientIp 规范化后的客户端 IP（为 null 或空时安全归入 "unknown"）
     * @return 限流决定（放行状态、剩余突发额度、精确 Retry-After 秒数、完全恢复的 Unix 秒时间戳）
     */
    public Decision tryAcquire(String clientIp) {
        if (!enabled()) {
            return new Decision(true, Integer.MAX_VALUE, 0L, 0L);
        }
        String key = (clientIp == null || clientIp.isEmpty()) ? "unknown" : clientIp;
        long nowUs = nowMicros();

        AtomicLong tatRef = buckets.get(key);
        if (tatRef == null) {
            if (buckets.size() >= MAX_BUCKETS) {
                evictExpired(nowUs);
            }
            if (buckets.size() >= MAX_BUCKETS) {
                tatRef = overflowTat;
            } else {
                tatRef = buckets.computeIfAbsent(key, k -> new AtomicLong(nowUs));
            }
        }
        return acquireOn(tatRef, nowUs);
    }

    private Decision acquireOn(AtomicLong tatRef, long nowUs) {
        while (true) {
            long tat = tatRef.get();
            long base = Math.max(nowUs, tat);
            long newTat = base + intervalUs;
            long allowAt = newTat - burstOffsetUs;
            if (nowUs < allowAt) {
                long retryUs = allowAt - nowUs;
                long retryAfterSec = Math.max(1L, (retryUs + 999_999L) / 1_000_000L);
                long resetEpochSec = toEpochSecondsCeil(base);
                return new Decision(false, 0, retryAfterSec, resetEpochSec);
            }
            if (tatRef.compareAndSet(tat, newTat)) {
                long remaining = (nowUs + burstOffsetUs - newTat) / intervalUs;
                long resetEpochSec = toEpochSecondsCeil(newTat);
                return new Decision(true, (int) Math.max(0L, remaining), 0L, resetEpochSec);
            }
        }
    }

    /** 单飞清理已完全恢复（tat <= now）的空闲桶，零状态损失、避免多线程同时扫描。 */
    private void evictExpired(long nowUs) {
        if (cleaning.compareAndSet(false, true)) {
            try {
                buckets.entrySet().removeIf(e -> e.getValue().get() <= nowUs);
            } finally {
                cleaning.set(false);
            }
        }
    }

    private long nowMicros() {
        Instant now = clock.instant();
        return now.getEpochSecond() * 1_000_000L + (now.getNano() / 1_000L);
    }

    private static long toEpochSecondsCeil(long micros) {
        if (micros <= 0) {
            return 0L;
        }
        return (micros + 999_999L) / 1_000_000L;
    }

    /**
     * 限流决定。
     *
     * @param allowed           是否放行
     * @param remaining         当前立即可用的剩余突发名额
     * @param retryAfterSeconds 被拒时距下一个可用名额的秒数（放行时为 0）
     * @param resetEpochSeconds 桶完全恢复满额的 Unix 秒时间戳（X-RateLimit-Reset）
     */
    public record Decision(boolean allowed, int remaining, long retryAfterSeconds, long resetEpochSeconds) {
    }

    /** 测试与运维观察用（返回当前活跃桶键数快照）。 */
    public Map<String, AtomicLong> snapshot() {
        return Map.copyOf(buckets);
    }
}
