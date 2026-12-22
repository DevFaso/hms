package com.example.hms.exception;

import com.example.hms.utility.MessageUtil;

/**
 * A support session could not be ended because its token could not be
 * revoked. The session stays registered and the caller is told so, never
 * answered as if it had ended. Not a mistake in the request, and trying again
 * can succeed: 503, in the caller's language.
 */
public final class SupportSessionNotEndedException extends RuntimeException {

    public static final String MESSAGE_KEY = "support.session.notEnded";

    public SupportSessionNotEndedException(Throwable cause) {
        super(MessageUtil.resolveOrRaw(MESSAGE_KEY), cause);
    }

    public String getMessageKey() {
        return MESSAGE_KEY;
    }
}
