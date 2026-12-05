package com.example.hms.upload;

import com.example.hms.utility.MessageUtil;

/**
 * The malware scanner could not check an upload (unreachable, too slow, or an
 * error reply), so the upload is refused: 503 in the caller's language, with
 * {@code Retry-After}. Nothing was stored.
 */
public class UploadScanUnavailableException extends RuntimeException {

    public static final String MESSAGE_KEY = "file.upload.scanUnavailable";
    public static final long RETRY_AFTER_SECONDS = 30;

    public UploadScanUnavailableException() {
        super(MessageUtil.resolveOrRaw(MESSAGE_KEY));
    }

    public String getMessageKey() {
        return MESSAGE_KEY;
    }

    public long getRetryAfterSeconds() {
        return RETRY_AFTER_SECONDS;
    }
}
