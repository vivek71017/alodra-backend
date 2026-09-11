package com.alodra.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.support.BasicAuthenticationInterceptor;
import org.springframework.web.client.RestClient;

import com.alodra.service.PaymentService;

@Configuration
public class RazorpayConfig {

    @Bean
    public RestClient razorpayRestClient(@Value("${razorpay.key-id}") String keyId,
                                          @Value("${razorpay.key-secret}") String keySecret) {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://api.razorpay.com/v1");
        if (keyId != null && !keyId.isBlank()) {
            builder = builder.requestInterceptor(new BasicAuthenticationInterceptor(keyId, keySecret));
        }
        // No key configured: the bean still exists (so the app starts), but any call
        // through it will 401 from Razorpay — PaymentService checks for blank keys
        // before calling out, so this is just a safety net, not the primary guard.
        return builder.build();
    }
}
