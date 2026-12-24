package com.example.hms.service.watch;

import com.example.hms.enums.WatchFunction;
import com.example.hms.enums.WatchRule;

import java.time.LocalDateTime;

/**
 * One finished request on a watched route: no user, no patient, no body, no query string. {@code status} is what the
 * caller was answered; {@code fault}, how the server was at fault, which a 400 can hide; null when it was not.
 */
public record WatchActivity(WatchFunction function, String method, boolean readsOnly, String route, int status,
                            WatchRule fault, long durationMs, LocalDateTime at) {

    /** The status of what is no request, and so was answered nothing: a medicine check that broke. */
    static final int NO_ANSWER = 0;

    boolean failed() {
        return fault != null;
    }

    /** A refusal (4xx) is neither: the request may have stopped before the part that fails. */
    boolean succeeded() {
        return !failed() && status < 400;
    }

    boolean sameRoute(String otherMethod, String otherRoute) {
        return method.equals(otherMethod) && route.equals(otherRoute);
    }
}
