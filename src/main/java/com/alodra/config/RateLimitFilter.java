package com.alodra.config;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.lang.NonNull;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Duration;
import java.util.regex.Pattern;

import com.alodra.service.AuthService;
import com.alodra.security.JwtAuthFilter;
import com.alodra.service.PhoneOtpService;

/**
 * Per-account lockout (in AuthService) stops brute-forcing one user; this stops an
 * attacker from spraying many different emails/phones from one IP, hammering
 * checkout/payment endpoints, or scraping the catalog.
 *
 * Backed by Redis (fixed-window counter via INCR+EXPIRE) so the limit is shared
 * across backend instances. Fails open (allows the request) if Redis is unreachable -
 * this is a rate limit, not an authentication decision, so a brief outage should
 * degrade to "unlimited" rather than take the whole app down. Contrast with
 * PhoneOtpService, which fails CLOSED on the same Redis dependency because there the
 * stakes are "did we actually verify this OTP", not "did we count this request".
 *
 * MUST run after JwtAuthFilter (see SecurityConfig's explicit addFilterBefore chain) -
 * the checkout/razorpay-order/admin rules below key on the authenticated principal,
 * which only exists once JwtAuthFilter has populated the SecurityContext.
 */
@Component
public class RateLimitFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(RateLimitFilter.class);
    private static final String KEY_PREFIX = "ratelimit:";

    private static final Pattern RAZORPAY_ORDER_PATH = Pattern.compile("^/api/v1/orders/[^/]+/razorpay-order$");

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final boolean trustForwardedHeaders;

    private final int authPerIp;
    private final Duration authWindow;
    private final int otpSendPerPhone;
    private final int otpSendPerIp;
    private final int otpVerifyPerPhone;
    private final Duration otpWindow;
    private final int checkoutPerUser;
    private final int razorpayOrderPerUser;
    private final Duration customerWindow;
    private final int adminPerUserPerMinute;
    private final int productSearchPerIpPerMinute;
    private final int webhookPerIpPerMinute;

    public RateLimitFilter(
            StringRedisTemplate redisTemplate,
            ObjectMapper objectMapper,
            @Value("${app.security.trust-forwarded-headers:false}") boolean trustForwardedHeaders,
            @Value("${app.rate-limit.auth-per-ip:15}") int authPerIp,
            @Value("${app.rate-limit.auth-window-minutes:5}") long authWindowMinutes,
            @Value("${app.rate-limit.otp-send-per-phone:3}") int otpSendPerPhone,
            @Value("${app.rate-limit.otp-send-per-ip:10}") int otpSendPerIp,
            @Value("${app.rate-limit.otp-verify-per-phone:5}") int otpVerifyPerPhone,
            @Value("${app.rate-limit.otp-window-minutes:10}") long otpWindowMinutes,
            @Value("${app.rate-limit.checkout-per-user:10}") int checkoutPerUser,
            @Value("${app.rate-limit.razorpay-order-per-user:10}") int razorpayOrderPerUser,
            @Value("${app.rate-limit.customer-window-minutes:10}") long customerWindowMinutes,
            @Value("${app.rate-limit.admin-per-user-per-minute:60}") int adminPerUserPerMinute,
            @Value("${app.rate-limit.product-search-per-ip-per-minute:60}") int productSearchPerIpPerMinute,
            @Value("${app.rate-limit.webhook-per-ip-per-minute:120}") int webhookPerIpPerMinute
    ) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
        this.trustForwardedHeaders = trustForwardedHeaders;
        this.authPerIp = authPerIp;
        this.authWindow = Duration.ofMinutes(authWindowMinutes);
        this.otpSendPerPhone = otpSendPerPhone;
        this.otpSendPerIp = otpSendPerIp;
        this.otpVerifyPerPhone = otpVerifyPerPhone;
        this.otpWindow = Duration.ofMinutes(otpWindowMinutes);
        this.checkoutPerUser = checkoutPerUser;
        this.razorpayOrderPerUser = razorpayOrderPerUser;
        this.customerWindow = Duration.ofMinutes(customerWindowMinutes);
        this.adminPerUserPerMinute = adminPerUserPerMinute;
        this.productSearchPerIpPerMinute = productSearchPerIpPerMinute;
        this.webhookPerIpPerMinute = webhookPerIpPerMinute;
    }

    @Override
    protected void doFilterInternal(@NonNull HttpServletRequest originalRequest,
                                     @NonNull HttpServletResponse response,
                                     @NonNull FilterChain filterChain) throws ServletException, IOException {
        String uri = originalRequest.getRequestURI();
        String method = originalRequest.getMethod();

        boolean isOtpSend = "POST".equals(method) && uri.equals("/api/v1/auth/send-otp");
        boolean isOtpVerify = "POST".equals(method) && uri.equals("/api/v1/auth/verify-otp");

        HttpServletRequest request = originalRequest;
        String phone = null;
        if (isOtpSend || isOtpVerify) {
            CachedBodyHttpServletRequest cached = new CachedBodyHttpServletRequest(originalRequest);
            request = cached;
            phone = extractPhone(cached.bodyAsString());
        }

        try {
            if (isOtpSend) {
                if (phone != null && !checkLimit("otp:send:phone:" + phone, otpSendPerPhone, otpWindow)) {
                    reject(response, "Too many OTP requests for this number. Please try again later.");
                    return;
                }
                if (!checkLimit("otp:send:ip:" + clientIp(request), otpSendPerIp, otpWindow)) {
                    reject(response, "Too many requests. Please try again later.");
                    return;
                }
            } else if (isOtpVerify) {
                if (phone != null && !checkLimit("otp:verify:phone:" + phone, otpVerifyPerPhone, otpWindow)) {
                    reject(response, "Too many attempts. Please request a new code shortly.");
                    return;
                }
                if (!checkLimit("otp:verify:ip:" + clientIp(request), otpSendPerIp, otpWindow)) {
                    reject(response, "Too many requests. Please try again later.");
                    return;
                }
            } else if (uri.startsWith("/api/v1/auth/")) {
                if (!checkLimit("auth:ip:" + clientIp(request) + ":" + uri, authPerIp, authWindow)) {
                    reject(response, "Too many requests. Please try again later.");
                    return;
                }
            } else if (uri.equals("/api/v1/contact") || uri.equals("/api/v1/orders/track")) {
                if (!checkLimit("public:ip:" + clientIp(request) + ":" + uri, authPerIp, authWindow)) {
                    reject(response, "Too many requests. Please try again later.");
                    return;
                }
            } else if ("POST".equals(method) && uri.equals("/api/v1/orders/checkout")) {
                String key = authenticatedUserId() != null
                        ? "checkout:user:" + authenticatedUserId()
                        : "checkout:ip:" + clientIp(request);
                if (!checkLimit(key, checkoutPerUser, customerWindow)) {
                    reject(response, "Too many checkout attempts. Please slow down and try again shortly.");
                    return;
                }
            } else if ("POST".equals(method) && RAZORPAY_ORDER_PATH.matcher(uri).matches()) {
                String key = authenticatedUserId() != null
                        ? "razorpay-order:user:" + authenticatedUserId()
                        : "razorpay-order:ip:" + clientIp(request);
                if (!checkLimit(key, razorpayOrderPerUser, customerWindow)) {
                    reject(response, "Too many payment attempts. Please slow down and try again shortly.");
                    return;
                }
            } else if (uri.startsWith("/api/v1/admin/") || uri.equals("/api/v1/products/admin/all")) {
                String key = authenticatedUserId() != null
                        ? "admin:user:" + authenticatedUserId()
                        : "admin:ip:" + clientIp(request);
                if (!checkLimit(key, adminPerUserPerMinute, Duration.ofMinutes(1))) {
                    reject(response, "Too many requests. Please try again later.");
                    return;
                }
            } else if ("GET".equals(method) && uri.equals("/api/v1/products")) {
                if (!checkLimit("products:ip:" + clientIp(request), productSearchPerIpPerMinute, Duration.ofMinutes(1))) {
                    reject(response, "Too many requests. Please try again later.");
                    return;
                }
            } else if ("POST".equals(method) && uri.equals("/api/v1/payments/razorpay/webhook")) {
                if (!checkLimit("webhook:ip:" + clientIp(request), webhookPerIpPerMinute, Duration.ofMinutes(1))) {
                    reject(response, "Too many requests.");
                    return;
                }
            }
        } catch (Exception e) {
            log.warn("Rate limiter could not reach Redis, failing open for this request", e);
        }

        filterChain.doFilter(request, response);
    }

    private boolean checkLimit(String suffix, int maxRequests, Duration window) {
        String key = KEY_PREFIX + suffix;
        Long count = redisTemplate.opsForValue().increment(key);
        if (count != null && count == 1L) {
            redisTemplate.expire(key, window);
        }
        return count == null || count <= maxRequests;
    }

    private void reject(HttpServletResponse response, String message) throws IOException {
        response.setStatus(429);
        response.setContentType("application/json");
        response.getWriter().write("{\"error\":\"" + message + "\"}");
    }

    private String authenticatedUserId() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated() || "anonymousUser".equals(auth.getPrincipal())) {
            return null;
        }
        return String.valueOf(auth.getPrincipal());
    }

    private String extractPhone(String body) {
        try {
            JsonNode node = objectMapper.readTree(body);
            JsonNode phoneNode = node.get("phone");
            return phoneNode == null ? null : phoneNode.asText(null);
        } catch (Exception e) {
            return null;
        }
    }

    private String clientIp(HttpServletRequest request) {
        if (trustForwardedHeaders) {
            String forwarded = request.getHeader("X-Forwarded-For");
            if (forwarded != null && !forwarded.isBlank()) {
                return forwarded.split(",")[0].trim();
            }
        }
        return request.getRemoteAddr();
    }
}
