package com.example.hms.config;

import com.example.hms.security.MinorPortalWriteInterceptor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Registers {@link MinorPortalWriteInterceptor} (QA D6502) on every handler: no path pattern, the interceptor
 * reads the matched route and keeps its own allow-list.
 *
 * <p>Through an {@link ObjectProvider}, like {@code RestrictedChartConfig}: {@code @WebMvcTest} slices load
 * {@code WebMvcConfigurer}s but not the services behind the interceptor, and a hard dependency here fails every
 * controller slice. A missing interceptor outside a slice is logged at startup.
 */
@Slf4j
@Configuration
public class MinorPortalWriteConfig implements WebMvcConfigurer {

    private final ObjectProvider<MinorPortalWriteInterceptor> interceptorProvider;

    public MinorPortalWriteConfig(ObjectProvider<MinorPortalWriteInterceptor> interceptorProvider) {
        this.interceptorProvider = interceptorProvider;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        MinorPortalWriteInterceptor interceptor = interceptorProvider.getIfAvailable();
        if (interceptor == null) {
            log.warn("[MINOR-PORTAL] No MinorPortalWriteInterceptor bean: a 13- or 14-year-old's write is NOT "
                + "refused up front. Expected in @WebMvcTest slices; a defect anywhere else.");
            return;
        }
        registry.addInterceptor(interceptor);
    }
}
