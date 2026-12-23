package com.example.hms.config;

import com.example.hms.service.watch.WatchActivityInterceptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** Wires the watch agents; the interceptor comes through a provider so a {@code @WebMvcTest} slice still starts. */
@Configuration
public class WatchAgentsConfig implements WebMvcConfigurer {

    private final ObjectProvider<WatchActivityInterceptor> interceptorProvider;

    public WatchAgentsConfig(ObjectProvider<WatchActivityInterceptor> interceptorProvider) {
        this.interceptorProvider = interceptorProvider;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        interceptorProvider.ifAvailable(registry::addInterceptor);
    }
}
