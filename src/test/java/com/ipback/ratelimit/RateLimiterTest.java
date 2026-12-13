package com.ipback.ratelimit;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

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
    void countsDownAndRejects() {
        MutableClock clock = new MutableClock();
        RateLimiter limiter = new RateLimiter(3, clock);
        assertThat(limiter.tryAcquire("ip")).isEqualTo(new RateLimiter.Decision(true, 2));
        assertThat(limiter.tryAcquire("ip")).isEqualTo(new RateLimiter.Decision(true, 1));
        assertThat(limiter.tryAcquire("ip")).isEqualTo(new RateLimiter.Decision(true, 0));
        assertThat(limiter.tryAcquire("ip")).isEqualTo(new RateLimiter.Decision(false, 0)); // 第 4 次被拒
    }

    @Test
    void independentKeys() {
        RateLimiter limiter = new RateLimiter(1, Clock.systemUTC());
        assertThat(limiter.tryAcquire("a").allowed()).isTrue();
        assertThat(limiter.tryAcquire("b").allowed()).isTrue(); // b 不受 a 影响
        assertThat(limiter.tryAcquire("a").allowed()).isFalse();
    }

    @Test
    void windowResetsAfterAMinute() {
        MutableClock clock = new MutableClock();
        RateLimiter limiter = new RateLimiter(1, clock);
        assertThat(limiter.tryAcquire("ip").allowed()).isTrue();
        assertThat(limiter.tryAcquire("ip").allowed()).isFalse();
        clock.advanceSeconds(60); // 下一窗口
        assertThat(limiter.tryAcquire("ip").allowed()).isTrue();
    }

    @Test
    void retryAfterWithinWindow() {
        MutableClock clock = new MutableClock();
        RateLimiter limiter = new RateLimiter(1, clock);
        assertThat(limiter.retryAfterSeconds()).isEqualTo(60); // 秒 0
        clock.advanceSeconds(59);
        assertThat(limiter.retryAfterSeconds()).isEqualTo(1); // 秒 59
    }

    @Test
    void staleBucketsEvicted() {
        MutableClock clock = new MutableClock();
        RateLimiter limiter = new RateLimiter(1, clock);
        for (int i = 0; i < 12_500; i++) {
            limiter.tryAcquire("ip-" + i);
        }
        clock.advanceSeconds(120);
        limiter.tryAcquire("later"); // 触发清理
        assertThat(limiter.snapshot()).hasSizeLessThanOrEqualTo(12_000);
    }

    @Test
    void sameMinuteOverflowSharesOneBucket() {
        // 当分钟桶数超过上限（模拟超大 IP 规模攻击）：新增键合并进溢出桶，
        // 内存有界；溢出桶同样受限流约束，攻击者灌满后新地址立即被拒
        MutableClock clock = new MutableClock();
        RateLimiter limiter = new RateLimiter(5, clock);
        for (int i = 0; i < 12_500; i++) {
            limiter.tryAcquire("attacker-" + i);
        }
        // 溢出桶已被攻击者的第 12,002..12,500 次请求灌满 → 新「客户端」直接被拒
        assertThat(limiter.tryAcquire("fresh-victim").allowed()).isFalse();
        // 存量桶（溢出前建立、只用了 1/5 额度）不受影响
        assertThat(limiter.tryAcquire("attacker-0").allowed()).isTrue();
        // 12,001 个个体桶 + 1 个溢出桶，内存有硬上界
        assertThat(limiter.snapshot()).hasSizeLessThanOrEqualTo(12_002);
    }
}
