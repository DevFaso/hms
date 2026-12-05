package com.example.hms.config;

import com.example.hms.upload.UploadAdmissionInterceptor;
import com.example.hms.upload.UploadLimiter;
import com.example.hms.upload.UploadScanGate;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Registers {@link UploadAdmissionInterceptor} for every path; it acts only on
 * multipart requests that carry a file. The limiter and the malware scan gate
 * are taken through an {@link ObjectProvider}, so the {@code @WebMvcTest} slices that load every
 * {@code WebMvcConfigurer} still start (#536), and still check file content.
 */
@Configuration
public class UploadAdmissionWebConfig implements WebMvcConfigurer {

    private final ObjectProvider<UploadLimiter> limiter;
    private final ObjectProvider<UploadScanGate> scanGate;

    public UploadAdmissionWebConfig(ObjectProvider<UploadLimiter> limiter, ObjectProvider<UploadScanGate> scanGate) {
        this.limiter = limiter;
        this.scanGate = scanGate;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new UploadAdmissionInterceptor(limiter, scanGate));
    }
}
