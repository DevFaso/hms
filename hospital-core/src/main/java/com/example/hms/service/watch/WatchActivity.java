package com.example.hms.service.watch;

import com.example.hms.enums.WatchFunction;

import java.time.LocalDateTime;

/** One finished request on a watched route: no user, no patient, no body, no query string. */
public record WatchActivity(WatchFunction function, String method, boolean readsOnly, String route, int status,
                            long durationMs, LocalDateTime at) {

    boolean failed() {
        return status >= 500;
    }

    /** A refusal (4xx) is neither: the request may have stopped before the part that fails. */
    boolean succeeded() {
        return status < 400;
    }

    boolean sameRoute(String otherMethod, String otherRoute) {
        return method.equals(otherMethod) && route.equals(otherRoute);
    }
}
