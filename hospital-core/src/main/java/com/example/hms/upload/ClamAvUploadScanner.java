package com.example.hms.upload;

import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.io.InputStream;

/**
 * The malware check by a clamd service ({@link ClamAvClient}), used when
 * {@code app.upload.scan.clamav.host} ({@code CLAMAV_HOST}) is set
 * (docs/runbooks/clamav.md).
 *
 * <p>{@code stream: OK} is {@link Verdict#CLEAN}, {@code ... FOUND} is
 * {@link Verdict#INFECTED}. An unreachable or silent clamd, or an error reply,
 * is an {@link IOException} (no verdict); a file longer than the stream limit
 * is a {@link ClamAvClient.ScanLimitExceededException}.
 */
@Slf4j
public class ClamAvUploadScanner implements UploadScanner {

    public static final String ENGINE_NAME = "clamav";

    private final ClamAvClient client;

    public ClamAvUploadScanner(ClamAvClient client) {
        this.client = client;
    }

    public ClamAvClient client() {
        return client;
    }

    @Override
    public String engine() {
        return ENGINE_NAME;
    }

    @Override
    public Verdict scan(Upload upload) throws IOException {
        try (InputStream in = upload.content().open()) {
            ClamAvClient.Reply reply = client.scan(in, upload.sizeBytes());
            if (reply.infected()) {
                // The signature name is for the operator; the sender and the audit get a generic refusal.
                log.warn("[UPLOAD] clamd refused a {} file of {} bytes: {}", upload.contentType(),
                    upload.sizeBytes(), reply.signature());
                return Verdict.INFECTED;
            }
            return Verdict.CLEAN;
        }
    }
}
