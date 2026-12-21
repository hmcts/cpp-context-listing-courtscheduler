package uk.gov.moj.cpp.courtscheduler.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.owasp.encoder.Encode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Puts the caller's CPP ids on every log line of a request and writes one exit line with
 * the status and duration. Reads request headers only. Runs before the authorisation
 * filter so that refused requests are logged too.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class RequestLogContextFilter extends OncePerRequestFilter {

    public static final String CORRELATION_ID = "correlationId";
    public static final String CAUSATION_ID = "causationId";
    public static final String REQUEST_ID = "requestId";
    public static final String ACTION = "action";

    /* package */ static final String CORRELATION_HEADER = "CPPCLIENTCORRELATIONID";
    /* package */ static final String CAUSATION_HEADER = "CPPCAUSATION";
    /* package */ static final String REQUEST_ID_HEADER = "CPPID";
    /* package */ static final int MAX_VALUE_LENGTH = 200;

    private static final Logger LOG = LoggerFactory.getLogger(RequestLogContextFilter.class);
    private static final String ACTUATOR_PATH = "/actuator";
    private static final String NOT_COMPLETED = "none";
    private static final String ABSENT = "-";
    private static final Pattern UNSAFE_CHARACTERS = Pattern.compile("[^A-Za-z0-9,._:/+\\- ]");

    @Override
    protected boolean shouldNotFilter(final HttpServletRequest request) {
        final String uri = request.getRequestURI();
        return uri != null && uri.contains(ACTUATOR_PATH);
    }

    @Override
    protected void doFilterInternal(final HttpServletRequest request,
                                    final HttpServletResponse response,
                                    final FilterChain chain) throws ServletException, IOException {
        final long startNs = System.nanoTime();
        final String action = clean(ActionMetricsInterceptor.resolveActionName(request));
        final String correlationId = clean(request.getHeader(CORRELATION_HEADER));
        final String causationId = clean(request.getHeader(CAUSATION_HEADER));
        final String requestId = clean(request.getHeader(REQUEST_ID_HEADER));
        put(ACTION, action);
        put(CORRELATION_ID, correlationId);
        put(CAUSATION_ID, causationId);
        put(REQUEST_ID, requestId);
        boolean completed = false;
        try {
            chain.doFilter(request, response);
            completed = true;
        } finally {
            LOG.info("{} {} action={} status={} durationMs={} correlationId={} causationId={} requestId={}",
                    clean(request.getMethod()),
                    clean(request.getRequestURI()),
                    action,
                    completed ? String.valueOf(response.getStatus()) : NOT_COMPLETED,
                    TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs),
                    orAbsent(correlationId),
                    orAbsent(causationId),
                    orAbsent(requestId));
            MDC.remove(ACTION);
            MDC.remove(CORRELATION_ID);
            MDC.remove(CAUSATION_ID);
            MDC.remove(REQUEST_ID);
        }
    }

    private static void put(final String key, final String value) {
        if (value != null) {
            MDC.put(key, value);
        }
    }

    private static String orAbsent(final String value) {
        return value == null ? ABSENT : value;
    }

    /* package */ static String clean(final String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        final String safe = Encode.forJava(UNSAFE_CHARACTERS.matcher(value.trim()).replaceAll("_"));
        return safe.length() <= MAX_VALUE_LENGTH ? safe : safe.substring(0, MAX_VALUE_LENGTH);
    }
}
