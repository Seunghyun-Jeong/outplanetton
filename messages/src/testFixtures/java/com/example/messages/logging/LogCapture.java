package com.example.messages.logging;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.slf4j.LoggerFactory;

/**
 * 테스트 동안 남는 로그를 MDC와 함께 모은다.
 * 콘솔 출력을 읽지 않는 이유: 테스트 JVM의 로그 설정은 처음 뜬 컨텍스트의 것이 남아, 테스트마다 패턴을 바꿀 수 없다.
 */
public final class LogCapture extends AppenderBase<ILoggingEvent> implements AutoCloseable {

    private final List<ILoggingEvent> events = new CopyOnWriteArrayList<>();
    private final Logger root = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);

    private LogCapture() {
    }

    /** 모든 로거의 로그를 모은다 */
    public static LogCapture capture() {
        LogCapture appender = new LogCapture();
        appender.setContext(appender.root.getLoggerContext());
        appender.start();
        appender.root.addAppender(appender);
        return appender;
    }

    @Override
    protected void append(ILoggingEvent event) {
        // MDC는 처음 읽을 때 복사되므로 로그를 찍은 스레드에서 지금 읽어 둔다
        event.prepareForDeferredProcessing();
        events.add(event);
    }

    /** 메시지에 이 문자열이 든 로그 */
    public List<ILoggingEvent> containing(String text) {
        return events.stream().filter(event -> event.getFormattedMessage().contains(text)).toList();
    }

    public static String requestId(ILoggingEvent event) {
        return event.getMDCPropertyMap().get("http.request.id");
    }

    @Override
    public void close() {
        root.detachAppender(this);
        stop();
    }
}
