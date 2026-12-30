package com.example.demo.auth;

import com.example.demo.controller.MessageController;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.*;

@Configuration
public class WebAuthConfig implements WebMvcConfigurer {
    private final AuthInterceptor auth;
    private final SecurityOrigins origins;
    public WebAuthConfig(AuthInterceptor auth, SecurityOrigins origins) {
        this.auth=auth; this.origins=origins;
    }
    @Override public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(auth).addPathPatterns("/**");
    }
    @Override public void addCorsMappings(CorsRegistry registry) {
        registry.addMapping("/api/**").allowedOrigins(origins.corsOrigins())
                .allowedMethods("GET","HEAD","POST","PUT","PATCH","DELETE","OPTIONS")
                .allowedHeaders("Content-Type","X-CSRF-Guard","Accept")
                .exposedHeaders(MessageController.RECIPIENT_AVAILABLE_HEADER)
                .allowCredentials(true).maxAge(600);
    }
}
