package com.aryan.dakiya.config;

import com.aryan.dakiya.common.ProblemWriter;
import com.aryan.dakiya.common.RequestSizeLimitFilter;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;

/** Servlet-level settings for the HTTP API. */
@Configuration
public class WebConfig {

    static final long MAX_EVENT_BYTES = 256 * 1024;

    /** Limits POST /v1/events to 256 KB. Runs before security so huge bodies are never read. */
    @Bean
    FilterRegistrationBean<RequestSizeLimitFilter> eventSizeLimit(ProblemWriter problems) {
        var registration = new FilterRegistrationBean<>(new RequestSizeLimitFilter(MAX_EVENT_BYTES, problems));
        registration.addUrlPatterns("/v1/events");
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 10);
        return registration;
    }
}
