package com.example.hms.upload;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.StringUtils;
import org.springframework.util.unit.DataSize;

/**
 * Chooses the malware scanner of uploads (docs/runbooks/clamav.md):
 * {@link ClamAvUploadScanner} when {@code app.upload.scan.clamav.host}
 * ({@code CLAMAV_HOST}) is set, else {@link NoOpUploadScanner} with one
 * warning at start-up. Declaring another {@link UploadScanner} bean replaces both.
 */
@Slf4j
@Configuration
public class UploadScanConfig {

    @Bean
    @ConditionalOnMissingBean(UploadScanner.class)
    public UploadScanner uploadScanner(
            @Value("${app.upload.scan.clamav.host:}") String host,
            @Value("${app.upload.scan.clamav.port:3310}") int port,
            @Value("${app.upload.scan.clamav.timeout-ms:10000}") int timeoutMs,
            @Value("${app.upload.scan.clamav.stream-max-length:25MB}") String streamMaxLength) {
        if (!StringUtils.hasText(host)) {
            log.warn("[UPLOAD] CLAMAV_HOST is not set: uploads are NOT scanned for malware "
                + "(docs/runbooks/clamav.md). Set it in every environment that takes real files.");
            return new NoOpUploadScanner();
        }
        ClamAvClient client = new ClamAvClient(host, port, timeoutMs, DataSize.parse(streamMaxLength).toBytes());
        log.info("[UPLOAD] uploads are scanned by clamd at {}:{} (timeout {} ms, stream limit {} bytes); "
            + "an upload that cannot be scanned is refused", client.host(), client.port(), timeoutMs,
            client.streamMaxBytes());
        return new ClamAvUploadScanner(client);
    }
}
