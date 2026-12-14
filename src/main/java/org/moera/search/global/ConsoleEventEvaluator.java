package org.moera.search.global;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.boolex.EventEvaluatorBase;

public class ConsoleEventEvaluator extends EventEvaluatorBase<ILoggingEvent> {

    @Override
    public boolean evaluate(ILoggingEvent event) {
        return event.getMDCPropertyMap().get("rid") == null && !event.getLoggerName().endsWith(".NamingClient");
    }

}
