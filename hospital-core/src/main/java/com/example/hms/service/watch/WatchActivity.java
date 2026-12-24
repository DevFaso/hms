package com.example.hms.service.watch;

import com.example.hms.enums.WatchFunction;

import java.time.LocalDateTime;

/**
 * One finished request on a watched route: no user, no patient, no body, no query string. {@code status} is what the
 * caller was answered; {@code failed}, that the server was at fault, which a 400 can hide.
 */
public record WatchActivity(WatchFunction function, String method, boolean readsOnly, String route, int status,
                            boolean failed, long durationMs, LocalDateTime at) {

    /** A refusal (4xx) is neither: the request may have stopped before the part that fails. */
    boolean succeeded() {
        return !failed && status < 400;
    }

    boolean sameRoute(String otherMethod, String otherRoute) {
        return method.equals(otherMethod) && route.equals(otherRoute);
    }
}
