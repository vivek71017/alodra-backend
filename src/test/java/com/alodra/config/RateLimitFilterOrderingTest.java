package com.alodra.config;

import com.alodra.entity.Category;
import com.alodra.repository.CategoryRepository;
import com.alodra.entity.Product;
import com.alodra.repository.ProductRepository;
import com.alodra.enums.Role;
import com.alodra.entity.User;
import com.alodra.repository.UserRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.junit.jupiter.SpringExtension;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.alodra.security.JwtAuthFilter;
import com.alodra.config.RateLimitFilter;
import com.alodra.config.SecurityConfig;

/**
 * Verifies the audit's filter-ordering fix (SecurityConfig now explicitly anchors
 * RateLimitFilter after JwtAuthFilter) actually holds at runtime, not just in the
 * registration code. If ordering ever regresses back to two independent
 * addFilterBefore(X, UsernamePasswordAuthenticationFilter.class) calls, RateLimitFilter
 * would silently fall back to IP-keying for checkout (no authenticated principal
 * available yet), and this test would start failing because both users — who share the
 * same MockMvc test-client remote address — would incorrectly share one limit bucket.
 *
 * REQUIRES DOCKER. Not runnable in this sandbox — written and reviewed, not executed.
 */
@ExtendWith(SpringExtension.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@Testcontainers
class RateLimitFilterOrderingTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("alodra_test").withUsername("test").withPassword("test");

    @Container
    static GenericContainer<?> redis = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    @DynamicPropertySource
    static void overrideProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.data.redis.host", redis::getHost);
        registry.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
        registry.add("app.jwt.secret", () -> "integration-test-only-secret-please-do-not-reuse-this-value");
        registry.add("razorpay.key-id", () -> "");
        // Tight limit so the test doesn't need dozens of requests to prove the point.
        registry.add("app.rate-limit.checkout-per-user", () -> "1");
        registry.add("app.rate-limit.customer-window-minutes", () -> "10");
    }

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private ProductRepository productRepository;
    @Autowired private CategoryRepository categoryRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private PasswordEncoder passwordEncoder;

    @Test
    void checkoutRateLimitIsKeyedPerUserNotSharedAcrossUsersOnSameIp() throws Exception {
        Category category = new Category();
        category.setSlug("ratelimit-test-category");
        category.setName("Rate Limit Test");
        category.setActive(true);
        category = categoryRepository.save(category);

        Product product = Product.builder()
                .slug("ratelimit-test-product")
                .name("Rate Limit Product")
                .category(category)
                .price(new BigDecimal("50.00"))
                .stockQuantity(100)
                .active(true)
                .build();
        product = productRepository.save(product);
        UUID productId = product.getId();

        String tokenA = registerLoginAndAddToCart("ratelimit-a@alodra.test", productId);
        String tokenB = registerLoginAndAddToCart("ratelimit-b@alodra.test", productId);

        // User A's first checkout consumes their per-user budget of 1.
        checkout(tokenA).andExpect(status().isCreated());
        // User A's second checkout (different cart item, but same user) should be limited.
        addToCart(tokenA, productId);
        checkout(tokenA).andExpect(status().is(429));

        // User B, from the same MockMvc client (== same remote address), must NOT be
        // affected by user A's limit — proves the key is per-user, which requires
        // JwtAuthFilter to have already run and populated the SecurityContext.
        checkout(tokenB).andExpect(status().isCreated());
    }

    private String registerLoginAndAddToCart(String email, UUID productId) throws Exception {
        User user = new User();
        user.setEmail(email);
        user.setPasswordHash(passwordEncoder.encode("correct-horse-battery"));
        user.setRole(Role.CUSTOMER);
        user.setEmailVerified(true);
        userRepository.save(user);

        var loginResult = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"%s\",\"password\":\"correct-horse-battery\"}".formatted(email)))
                .andExpect(status().isOk())
                .andReturn();
        String token = objectMapper.readTree(loginResult.getResponse().getContentAsString()).get("accessToken").asText();
        addToCart(token, productId);
        return token;
    }

    private void addToCart(String token, UUID productId) throws Exception {
        mockMvc.perform(post("/api/v1/cart/items")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"productId\":\"%s\",\"quantity\":1}".formatted(productId)))
                .andExpect(status().isOk());
    }

    private org.springframework.test.web.servlet.ResultActions checkout(String token) throws Exception {
        return mockMvc.perform(post("/api/v1/orders/checkout")
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"shippingAddress":{"recipientName":"Rate Limit Test","phone":"9999999999",
                        "line1":"1 Test St","city":"Mumbai","state":"MH","postalCode":"400001","country":"IN"}}
                        """));
    }
}
