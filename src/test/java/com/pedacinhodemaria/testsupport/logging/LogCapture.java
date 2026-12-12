package com.pedacinhodemaria.testsupport.logging;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.core.read.ListAppender;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Captura, em teste, os eventos de UM logger do Logback, para provar o que foi (e o que não foi) registrado.
 *
 * Uso: {@code try (LogCapture capture = LogCapture.of(MinhaClasse.class)) { ...; capture.assertNoneContain(...); }}
 *
 * Isolamento: o appender tem nome único e só é ligado ao logger pedido; o nível é baixado para TRACE durante a
 * captura (para não depender da configuração) e o nível anterior é restaurado no close(), que também desliga e para
 * o appender. Sempre use try-with-resources.
 */
public final class LogCapture implements AutoCloseable {

    private final Logger logger;
    private final Level previousLevel;
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    private boolean closed;

    private LogCapture(Logger logger) {
        this.logger = logger;
        this.previousLevel = logger.getLevel();
        appender.setName("LogCapture-" + UUID.randomUUID());
        appender.setContext(logger.getLoggerContext());
        appender.start();
        logger.addAppender(appender);
        logger.setLevel(Level.TRACE);
    }

    public static LogCapture of(Class<?> type) {
        return of(type.getName());
    }

    public static LogCapture of(String loggerName) {
        return new LogCapture((Logger) LoggerFactory.getLogger(loggerName));
    }

    /** Cópia dos eventos capturados até agora. */
    public List<ILoggingEvent> events() {
        synchronized (appender.list) {
            return List.copyOf(appender.list);
        }
    }

    /** Mensagens já formatadas (com os argumentos aplicados). */
    public List<String> messages() {
        return events().stream().map(ILoggingEvent::getFormattedMessage).toList();
    }

    /**
     * Falha se qualquer sentinela aparecer em algum evento: mensagem formatada, modelo da mensagem, argumentos, MDC ou
     * qualquer exceção anexada (tipo e mensagem de toda a cadeia de causas).
     */
    public void assertNoneContain(String... sentinels) {
        for (ILoggingEvent event : events()) {
            // cada parte é examinada separadamente: juntá-las com um separador criaria falsos positivos
            for (String part : searchableParts(event)) {
                for (String sentinel : sentinels) {
                    if (sentinel != null && !sentinel.isEmpty() && part.contains(sentinel)) {
                        throw new AssertionError("valor sensível registrado no log (" + describe(sentinel) + ") em: "
                                + event.getLoggerName() + " " + event.getLevel());
                    }
                }
            }
        }
    }

    /** Falha se algum evento carregar uma exceção (stack trace) anexada. */
    public void assertNoThrowable() {
        for (ILoggingEvent event : events()) {
            if (event.getThrowableProxy() != null) {
                throw new AssertionError("evento com exceção anexada: " + event.getLoggerName() + " "
                        + event.getLevel() + " " + event.getThrowableProxy().getClassName());
            }
        }
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        logger.detachAppender(appender);
        appender.stop();
        logger.setLevel(previousLevel);
    }

    private static List<String> searchableParts(ILoggingEvent event) {
        List<String> parts = new ArrayList<>();
        parts.add(String.valueOf(event.getFormattedMessage()));
        parts.add(String.valueOf(event.getMessage()));
        if (event.getArgumentArray() != null) {
            for (Object argument : event.getArgumentArray()) {
                parts.add(argument instanceof Object[] array ? Arrays.deepToString(array) : String.valueOf(argument));
            }
        }
        Map<String, String> mdc = event.getMDCPropertyMap();
        if (mdc != null) {
            mdc.forEach((key, value) -> {
                parts.add(String.valueOf(key));
                parts.add(String.valueOf(value));
            });
        }
        for (IThrowableProxy proxy = event.getThrowableProxy(); proxy != null; proxy = proxy.getCause()) {
            parts.add(String.valueOf(proxy.getClassName()));
            parts.add(String.valueOf(proxy.getMessage()));
        }
        return parts;
    }

    /** Não repete o valor sensível na mensagem de falha do próprio teste. */
    private static String describe(String sentinel) {
        return sentinel.length() + " caracteres, começa com '" + sentinel.codePoints().limit(2)
                .collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append) + "'";
    }
}
