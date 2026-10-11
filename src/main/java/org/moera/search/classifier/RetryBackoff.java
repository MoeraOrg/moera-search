package org.moera.search.classifier;

import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.concurrent.ThreadLocalRandom;

public class RetryBackoff {

    private int failures;

    public void reset() {
        failures = 0;
    }

    public Duration nextDelay(String retryAfter) {
        long ceiling = Math.min(60_000L, 1000L << failures);
        failures = Math.min(failures + 1, 6);
        long jitter = (long) (ThreadLocalRandom.current().nextDouble() * (ceiling / 2));
        long minimum = Math.max(ceiling / 2, retryAfterMillis(retryAfter));
        return Duration.ofMillis(minimum > Long.MAX_VALUE - jitter ? Long.MAX_VALUE : minimum + jitter);
    }

    private long retryAfterMillis(String retryAfter) {
        if (retryAfter == null) {
            return 0;
        }
        try {
            return Duration.ofSeconds(Math.max(0, Long.parseLong(retryAfter.strip()))).toMillis();
        } catch (NumberFormatException | ArithmeticException e) {
            try {
                var deadline = ZonedDateTime.parse(retryAfter.strip(), DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
                return Math.max(0, Duration.between(Instant.now(), deadline).toMillis());
            } catch (DateTimeParseException | ArithmeticException ignored) {
                return 0;
            }
        }
    }

}
