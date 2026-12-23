package com.example.hms.service.watch;

import com.example.hms.enums.WatchFunction;
import com.example.hms.security.ReadsOnly;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpMethod;
import org.springframework.lang.NonNull;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;

/**
 * Notes each finished request on a watched route for the watch agents: the method, the route PATTERN, the response code
 * and the time it took. Never the address with its ids, the user, the body or the query string. Does nothing where the
 * agents are off (no {@link WatchActivityLog}).
 */
@Component
public class WatchActivityInterceptor implements HandlerInterceptor {

    static final String STARTED = WatchActivityInterceptor.class.getName() + ".started";

    private final ObjectProvider<WatchActivityLog> activityLogProvider;

    public WatchActivityInterceptor(ObjectProvider<WatchActivityLog> activityLogProvider) {
        this.activityLogProvider = activityLogProvider;
    }

    @Override
    public boolean preHandle(@NonNull HttpServletRequest request, @NonNull HttpServletResponse response,
                             @NonNull Object handler) {
        request.setAttribute(STARTED, System.nanoTime());
        return true;
    }

    @Override
    public void afterCompletion(@NonNull HttpServletRequest request, @NonNull HttpServletResponse response,
                                @NonNull Object handler, Exception ex) {
        WatchActivityLog activityLog = activityLogProvider.getIfAvailable();
        Object pattern = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        if (activityLog == null || pattern == null || !(request.getAttribute(STARTED) instanceof Long started)) {
            return;
        }
        int status = ex != null ? HttpServletResponse.SC_INTERNAL_SERVER_ERROR : response.getStatus();
        long durationMs = (System.nanoTime() - started) / 1_000_000;
        WatchFunction.ofRoute(pattern.toString()).ifPresent(function ->
            activityLog.note(function, request.getMethod(), readsOnly(request, handler), pattern.toString(), status,
                durationMs));
    }

    /** A search sent as a POST changes nothing either: the endpoint says so itself. */
    private static boolean readsOnly(HttpServletRequest request, Object handler) {
        return HttpMethod.GET.matches(request.getMethod()) || HttpMethod.HEAD.matches(request.getMethod())
            || handler instanceof HandlerMethod method && method.hasMethodAnnotation(ReadsOnly.class);
    }
}
