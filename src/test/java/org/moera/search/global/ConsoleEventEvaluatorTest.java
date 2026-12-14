package org.moera.search.global;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Collections;
import java.util.Map;

import ch.qos.logback.classic.spi.LoggingEvent;
import org.junit.jupiter.api.Test;

class ConsoleEventEvaluatorTest {

    private final ConsoleEventEvaluator evaluator = new ConsoleEventEvaluator();

    @Test
    void suppressesRequestEventsUntilTheRequestIdIsCleared() {
        String logger = "org.moera.search.Workload";

        assertThat(evaluator.evaluate(event(logger, Map.of()))).isTrue();
        assertThat(evaluator.evaluate(event(logger, Map.of("rid", "123abc")))).isFalse();
        assertThat(evaluator.evaluate(event(logger, Collections.singletonMap("rid", null)))).isTrue();
    }

    @Test
    void suppressesOnlyTheExactNamingClientSuffix() {
        assertThat(evaluator.evaluate(event("org.moera.lib.NamingClient", Map.of()))).isFalse();
        assertThat(evaluator.evaluate(event("org.moera.lib.OtherNamingClient", Map.of()))).isTrue();
    }

    private static LoggingEvent event(String logger, Map<String, String> mdc) {
        var event = new LoggingEvent();
        event.setLoggerName(logger);
        event.setMDCPropertyMap(mdc);
        return event;
    }

}
