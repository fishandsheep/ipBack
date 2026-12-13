package com.ipback.ratelimit;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class RateLimiterTest {

    /** 可手动拨动的时钟。 */
    private static final class MutableClock extends Clock {
        private volatile Instant now = Instant.ofEpochSecond(0);

        void advanceSeconds(long s) {
            now = now.plusSeconds(s);
        }

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public java.time.ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }
    }

    @Test
    void disabledAlwaysAllows() {
        RateLimiter limiter = new RateLimiter(0, Clock.systemUTC());
        assertThat(limiter.enabled()).isFalse();
        assertThat(limiter.tryAcquire("1.2.3.4").allowed()).isTrue();
    }

    @Test
    void countsDownRejectsAndGivesExactRetryAfter() {
        MutableClock clock = new MutableClock();
        RateLimiter limiter = new RateLimiter(3, clock); // 1 token per 20s

        RateLimiter.Decision d1 = limiter.tryAcquire("ip");
        RateLimiter.Decision d2 = limiter.tryAcquire("ip");
        RateLimiter.Decision d3 = limiter.tryAcquire("ip");
        RateLimiter.Decision d4 = limiter.tryAcquire("ip");

        assertThat(d1.allowed()).isTrue();
        assertThat(d1.remaining()).isEqualTo(2);
        assertThat(d2.allowed()).isTrue();
        assertThat(d2.remaining()).isEqualTo(1);
        assertThat(d3.allowed()).isTrue();
        assertThat(d3.remaining()).isEqualTo(0);

        assertThat(d4.allowed()).isFalse();
        assertThat(d4.remaining()).isEqualTo(0);
        assertThat(d4.retryAfterSeconds()).isEqualTo(20); // exact GCRA interval

        // 19s 后仍差 1s
        clock.advanceSeconds(19);
        RateLimiter.Decision d5 = limiter.tryAcquire("ip");
        assertThat(d5.allowed()).isFalse();
        assertThat(d5.retryAfterSeconds()).isEqualTo(1);

        // 20s 后恢复 1 个名额
        clock.advanceSeconds(1);
        assertThat(limiter.tryAcquire("ip").allowed()).isTrue();
    }

    @Test
    void preventsMinuteBoundaryDoubleBurst() {
        // 经典固定窗口缺陷：00:59 打满 3 次 + 01:00 再打 3 次 = 2 秒内 6 次。GCRA 彻底杜绝。
        MutableClock clock = new MutableClock();
        clock.advanceSeconds(59);
        RateLimiter limiter = new RateLimiter(3, clock);

        assertThat(limiter.tryAcquire("ip").allowed()).isTrue();
        assertThat(limiter.tryAcquire("ip").allowed()).isTrue();
        assertThat(limiter.tryAcquire("ip").allowed()).isTrue();

        clock.advanceSeconds(1); // 跨分钟边界到 01:00
        RateLimiter.Decision next = limiter.tryAcquire("ip");
        assertThat(next.allowed()).isFalse();
        assertThat(next.retryAfterSeconds()).isEqualTo(19);
    }

    @Test
    void independentKeys() {
        RateLimiter limiter = new RateLimiter(1, Clock.fixed(Instant.ofEpochSecond(1000), ZoneOffset.UTC));
        assertThat(limiter.tryAcquire("a").allowed()).isTrue();
        assertThat(limiter.tryAcquire("b").allowed()).isTrue();
        assertThat(limiter.tryAcquire("a").allowed()).isFalse();
    }

    @Test
    void nullAndEmptyKeysDoNotThrow() {
        RateLimiter limiter = new RateLimiter(2, Clock.fixed(Instant.ofEpochSecond(1000), ZoneOffset.UTC));
        assertThat(limiter.tryAcquire(null).allowed()).isTrue();
        assertThat(limiter.tryAcquire("").allowed()).isTrue();
        assertThat(limiter.tryAcquire(null).allowed()).isFalse();
    }

    @Test
    void windowRecoversAfterAMinute() {
        MutableClock clock = new MutableClock();
        RateLimiter limiter = new RateLimiter(1, clock);
        assertThat(limiter.tryAcquire("ip").allowed()).isTrue();
        assertThat(limiter.tryAcquire("ip").allowed()).isFalse();
        clock.advanceSeconds(60);
        assertThat(limiter.tryAcquire("ip").allowed()).isTrue();
    }

    @Test
    void staleBucketsEvictedLosslessly() {
        MutableClock clock = new MutableClock();
        RateLimiter limiter = new RateLimiter(1, clock);
        for (int i = 0; i < 12_500; i++) {
            limiter.tryAcquire("ip-" + i);
        }
        clock.advanceSeconds(120);
        limiter.tryAcquire("later"); // 触发单飞清理
        assertThat(limiter.snapshot()).hasSize(1);
    }

    @Test
    void sameWindowOverflowRoutesToDedicatedOverflowBucket() {
        MutableClock clock = new MutableClock();
        RateLimiter limiter = new RateLimiter(5, clock);
        for (int i = 0; i < 12_500; i++) {
            limiter.tryAcquire("attacker-" + i);
        }
        // 溢出桶已被灌满 → 新地址立即被拒
        assertThat(limiter.tryAcquire("fresh-victim").allowed()).isFalse();
        // 存量正常用户（只用了 1/5）不受影响
        assertThat(limiter.tryAcquire("attacker-0").allowed()).isTrue();
        // map 严格封顶于 MAX_BUCKETS（溢出桶独立于 map）
        assertThat(limiter.snapshot()).hasSizeLessThanOrEqualTo(12_000);
    }

    @Test
    void concurrentAcquisitionsHonorExactLimit() throws Exception {
        Clock fixed = Clock.fixed(Instant.ofEpochSecond(1_700_000_000L), ZoneOffset.UTC);
        RateLimiter limiter = new RateLimiter(50, fixed);
        int threads = 8;
        int totalCalls = 400;
        AtomicInteger allowed = new AtomicInteger();

        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Callable<Void>> tasks = new ArrayList<>();
            for (int i = 0; i < totalCalls; i++) {
                tasks.add(() -> {
                    if (limiter.tryAcquire("203.0.113.7").allowed()) {
                        allowed.incrementAndGet();
                    }
                    return null;
                });
            }
            for (Future<Void> f : pool.invokeAll(tasks)) {
                f.get();
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(allowed.get()).isEqualTo(50);
    }
}
