package com.example.demo.web;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.web.servlet.config.annotation.AsyncSupportConfigurer;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** Spring's default unbounded SimpleAsyncTaskExecutor is unsuitable for SSE. */
@Configuration
public class AiAsyncMvcConfig implements WebMvcConfigurer {
    @Bean(name = "aiMvcExecutor")
    public ThreadPoolTaskExecutor aiMvcExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(4);
        executor.setMaxPoolSize(16);
        executor.setQueueCapacity(16);
        executor.setThreadNamePrefix("ai-mvc-");
        // Default AbortPolicy rejects saturated queue; MVC error advice maps rejection.
        executor.setWaitForTasksToCompleteOnShutdown(false);
        return executor;
    }
    @Override public void configureAsyncSupport(AsyncSupportConfigurer configurer) {
        configurer.setTaskExecutor(aiMvcExecutor());
        configurer.setDefaultTimeout(150_000L);
    }
}
