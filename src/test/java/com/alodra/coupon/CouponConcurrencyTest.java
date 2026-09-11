package com.alodra.coupon;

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
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.alodra.entity.Coupon;
import com.alodra.repository.CouponRepository;
import com.alodra.enums.DiscountType;

/**
 * Same pattern/rationale as OrderConcurrencyTest — the coupon-redemption half of
 * the audit's High-1 finding. maxRedemptions=1, two concurrent checkouts using the
 * same coupon code, plenty of stock so the *stock* lock never becomes the bottleneck
 * here — only the coupon row lock is under test.
 *
 * REQUIRES DOCKER. Not runnable in this sandbox — written and reviewed, not executed.
 */
@ExtendWith(SpringExtension.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@Testcontainers
class CouponConcurrencyTest {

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
    }

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private ProductRepository productRepository;
    @Autowired private CategoryRepository categoryRepository;
    @Autowired private CouponRepository couponRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private PasswordEncoder passwordEncoder;

    @Test
    void concurrentCheckoutWithSingleUseCouponRedeemsOnlyOnce() throws Exception {
        Category category = new Category();
        category.setSlug("coupon-race-category");
        category.setName("Coupon Race Test");
        category.setActive(true);
        category = categoryRepository.save(category);

        // Plenty of stock — this test isolates the coupon lock, not the stock lock.
        Product product = Product.builder()
                .slug("coupon-race-product")
                .name("Coupon Race Product")
                .category(category)
                .price(new BigDecimal("100.00"))
                .stockQuantity(50)
                .active(true)
                .build();
        product = productRepository.save(product);
        UUID productId = product.getId();

        Coupon coupon = new Coupon();
        coupon.setCode("RACE1USE");
        coupon.setDiscountType(DiscountType.FIXED);
        coupon.setDiscountValue(new BigDecimal("10.00"));
        coupon.setMaxRedemptions(1);
        coupon.setActive(true);
        coupon.setExpiresAt(Instant.now().plus(1, ChronoUnit.DAYS));
        couponRepository.save(coupon);

        String tokenA = registerLoginAndAddToCart("coupon-race-a@alodra.test", productId);
        String tokenB = registerLoginAndAddToCart("coupon-race-b@alodra.test", productId);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        Callable<Integer> checkoutA = () -> checkoutStatus(tokenA);
        Callable<Integer> checkoutB = () -> checkoutStatus(tokenB);

        Future<Integer> futureA = pool.submit(checkoutA);
        Future<Integer> futureB = pool.submit(checkoutB);
        int statusA = futureA.get();
        int statusB = futureB.get();
        pool.shutdown();

        long successCount = List.of(statusA, statusB).stream().filter(s -> s == 201).count();
        assertThat(successCount).as("exactly one of the two concurrent redemptions should succeed").isEqualTo(1);

        int finalRedemptions = couponRepository.findById(coupon.getId()).orElseThrow().getTimesRedeemed();
        assertThat(finalRedemptions).as("timesRedeemed must never exceed maxRedemptions").isEqualTo(1);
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

        mockMvc.perform(post("/api/v1/cart/items")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"productId\":\"%s\",\"quantity\":1}".formatted(productId)))
                .andExpect(status().isOk());

        return token;
    }

    private int checkoutStatus(String token) throws Exception {
        return mockMvc.perform(post("/api/v1/orders/checkout")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"shippingAddress":{"recipientName":"Coupon Race","phone":"9999999999",
                                "line1":"1 Test St","city":"Mumbai","state":"MH","postalCode":"400001","country":"IN"},
                                "couponCode":"RACE1USE"}
                                """))
                .andReturn().getResponse().getStatus();
    }
}
