package za.co.neroland.nerolink.telemetry;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;

/**
 * Log4j2 appender that feeds {@link NeroLinkTelemetry}. Minecraft routes essentially every failure
 * through log4j — handled errors, event-bus listener exceptions, and the crash report itself — so
 * listening on the root logger catches NeroLink failures without mixins. Filtering (NeroLink-only),
 * de-dup, rate-limiting and PII scrubbing all happen in {@link NeroLinkTelemetry}; this only selects
 * candidate log events.
 */
final class SentryLogAppender extends AbstractAppender {

    SentryLogAppender() {
        super("NeroLinkSentry", null, null, true, Property.EMPTY_ARRAY);
    }

    /**
     * Never throws: this appender sits on the root logger, so an exception here would turn another mod's
     * ordinary error log into a game crash.
     */
    @Override
    public void append(LogEvent event) {
        try {
            appendGuarded(event);
        } catch (RuntimeException | LinkageError | StackOverflowError e) {
            // Telemetry is best effort; drop this event.
        }
    }

    private static void appendGuarded(LogEvent event) {
        if (!NeroLinkTelemetry.isActive()) {
            return;
        }
        Level level = event.getLevel();
        if (!level.isMoreSpecificThan(Level.ERROR)) {
            return;
        }
        Throwable thrown = event.getThrown();
        if (thrown != null) {
            if (NeroLinkTelemetry.touchesNeroLink(thrown)) {
                NeroLinkTelemetry.capture(thrown);
            }
        } else if (level == Level.FATAL) {
            String message = event.getMessage() == null ? null : event.getMessage().getFormattedMessage();
            if (message != null && message.contains("za.co.neroland.nerolink")) {
                NeroLinkTelemetry.captureMessage(message);
            }
        }
    }
}
