package com.alodra.config;

import com.alodra.entity.Category;
import com.alodra.repository.CategoryRepository;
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

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;


/**
 * Fills a real gap the original audit flagged (Medium-3): no test previously asserted
 * a non-admin JWT actually gets 403 on an admin endpoint, or that a tampered JWT is
 * rejected outright. Every other test in this codebase either mocks security away or
 * only tests the happy path.
 *
 * REQUIRES DOCKER. Not runnable in this sandbox — written and reviewed, not executed.
 */
@ExtendWith(SpringExtension.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@Testcontainers
class AuthorizationRegressionTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("alodra_test").withUsername("test").withPassword("test");

    @Container
    static GenericContainer<?> redis = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    private static final String JWT_SECRET = "integration-test-only-secret-please-do-not-reuse-this-value";

    @DynamicPropertySource
    static void overrideProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.data.redis.host", redis::getHost);
        registry.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
        registry.add("app.jwt.secret", () -> JWT_SECRET);
        registry.add("razorpay.key-id", () -> "");
    }

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private UserRepository userRepository;
    @Autowired private CategoryRepository categoryRepository;
    @Autowired private PasswordEncoder passwordEncoder;

    @Test
    void adminEndpointWithoutAnyTokenIsRejected() throws Exception {
        mockMvc.perform(get("/api/v1/admin/customers"))
                .andExpect(status().isForbidden());
    }

    @Test
    void adminEndpointWithACustomerTokenIsForbidden() throws Exception {
        String email = "plain-customer@alodra.test";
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

        // A CUSTOMER-role JWT, valid and correctly signed, still must not reach an
        // ADMIN-only endpoint — this is the exact scenario the original audit's
        // endpoint matrix asserted was already true; this test makes it a real,
        // automated regression check instead of a manually-verified claim.
        mockMvc.perform(get("/api/v1/admin/customers").header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden());
    }

    @Test
    void productsAdminAllEndpointIsAlsoForbiddenForCustomers() throws Exception {
        // Regression test for the audit's Low-2 finding: /api/v1/products/admin/all sits
        // under the public GET /api/v1/products/** URL pattern at the filter-chain
        // level, so this specifically proves the method-level @PreAuthorize is doing the
        // actual enforcement — not an accident of the URL matcher.
        String email = "plain-customer-2@alodra.test";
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

        mockMvc.perform(get("/api/v1/products/admin/all").header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden());

        // And with no token at all, it's a public-shaped route that still requires auth
        // (403, Spring Security's default entry point here since no httpBasic/formLogin
        // is configured), not a silent catalog leak (200) — confirming the filter-chain
        // permitAll for GET /api/v1/products/** does not actually expose this sub-route.
        mockMvc.perform(get("/api/v1/products/admin/all"))
                .andExpect(status().isForbidden());
    }

    @Test
    void tamperedJwtSignatureIsRejected() throws Exception {
        String realToken = io.jsonwebtoken.Jwts.builder()
                .subject(java.util.UUID.randomUUID().toString())
                .claim("role", "ADMIN")
                .expiration(java.util.Date.from(java.time.Instant.now().plusSeconds(900)))
                .signWith(io.jsonwebtoken.security.Keys.hmacShaKeyFor(
                        JWT_SECRET.getBytes(java.nio.charset.StandardCharsets.UTF_8)))
                .compact();

        // Flip the last character of the signature — an attacker without the real
        // secret trying to forge/escalate a token this way.
        String tampered = realToken.substring(0, realToken.length() - 1)
                + (realToken.charAt(realToken.length() - 1) == 'a' ? 'b' : 'a');

        mockMvc.perform(get("/api/v1/admin/customers").header("Authorization", "Bearer " + tampered))
                .andExpect(status().isForbidden()); // treated as unauthenticated, not "trusted anyway"
    }

    @Test
    void unauthenticatedCheckoutIsRejected() throws Exception {
        mockMvc.perform(post("/api/v1/orders/checkout")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"shippingAddress":{"recipientName":"No Auth","phone":"9999999999",
                                "line1":"1 Test St","city":"Mumbai","state":"MH","postalCode":"400001","country":"IN"}}
                                """))
                .andExpect(status().isForbidden());
    }
}
