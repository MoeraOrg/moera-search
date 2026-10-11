package org.moera.search.classifier;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;

import org.junit.jupiter.api.Test;

class RetryBackoffTest {

    @Test
    void growsExponentiallyAndCapsTheLocalDelay() {
        var backoff = new RetryBackoff();

        assertThat(backoff.nextDelay(null).toMillis()).isBetween(500L, 999L);
        assertThat(backoff.nextDelay(null).toMillis()).isBetween(1000L, 1999L);
        assertThat(backoff.nextDelay(null).toMillis()).isBetween(2000L, 3999L);
        for (int i = 0; i < 20; i++) {
            backoff.nextDelay(null);
        }
        assertThat(backoff.nextDelay(null).toMillis()).isBetween(30_000L, 59_999L);
    }

    @Test
    void addsJitterAndResetsAfterSuccess() {
        var backoff = new RetryBackoff();

        assertThat(backoff.nextDelay(null).toMillis()).isBetween(500L, 999L);
        assertThat(backoff.nextDelay(null).toMillis()).isBetween(1000L, 1999L);
        var delays = new HashSet<Duration>();
        for (int i = 0; i < 20; i++) {
            backoff.reset();
            var delay = backoff.nextDelay(null);
            assertThat(delay.toMillis()).isBetween(500L, 999L);
            delays.add(delay);
        }
        assertThat(delays).hasSizeGreaterThan(1);
    }

    @Test
    void honorsRetryAfterSecondsEvenBeyondTheLocalCap() {
        var backoff = new RetryBackoff();

        assertThat(backoff.nextDelay("120").toMillis()).isBetween(120_000L, 120_499L);
    }

    @Test
    void honorsRetryAfterHttpDate() {
        var backoff = new RetryBackoff();
        var deadline = Instant.now().plusSeconds(120).truncatedTo(ChronoUnit.SECONDS);
        String header = deadline.atZone(ZoneOffset.UTC).format(DateTimeFormatter.RFC_1123_DATE_TIME);

        var before = Instant.now();
        var delay = backoff.nextDelay(header);
        var after = Instant.now();

        assertThat(delay.toMillis()).isBetween(
            Duration.between(after, deadline).toMillis(), Duration.between(before, deadline).toMillis() + 499);
    }

    @Test
    void expiredNegativeInvalidAndOverflowingHeadersUseLocalBackoff() {
        for (String header : new String[]{"Thu, 1 Jan 1970 00:00:00 GMT", "-1", "invalid", "999999999999999999999"}) {
            var backoff = new RetryBackoff();
            assertThat(backoff.nextDelay(header).toMillis()).isBetween(500L, 999L);
        }
    }

}
