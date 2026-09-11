package com.alodra;

import com.alodra.service.EmailService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.junit.jupiter.SpringExtension;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.alodra.entity.Cart;

/**
 * Unlike every other test in this codebase (which mocks the repository layer), this one
 * runs against a REAL Postgres and REAL Redis via Testcontainers — meaning it actually
 * exercises Flyway's full migration chain (V1...V13), Spring Security's real filter
 * chain, and Hibernate's real SQL, not a mocked stand-in for any of them.
 *
 * REQUIRES DOCKER RUNNING LOCALLY. Testcontainers needs a Docker daemon to pull and start
 * the postgres/redis images — this is why it's a separate slower "integration" test
 * rather than part of the fast unit test suite. Run with: mvn test
 * (If Docker isn't available, this test class will fail to start the containers —
 * that's expected in this sandbox, which has neither Docker nor network to pull images.)
 */
@ExtendWith(SpringExtension.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@Testcontainers
class FullUserJourneyIntegrationTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("alodra_test")
            .withUsername("test")
            .withPassword("test");

    @Container
    static GenericContainer<?> redis = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    @DynamicPropertySource
    static void overrideProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.data.redis.host", redis::getHost);
        registry.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
        // A throwaway 256-bit+ secret — this is a test-only context, never a real deployment.
        registry.add("app.jwt.secret", () -> "integration-test-only-secret-please-do-not-reuse-this-value");
        registry.add("razorpay.key-id", () -> "");
    }

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;

    // Real SMTP is never called in tests — but we still want to capture the OTP that
    // *would* have been emailed, so the test can complete the verification step itself.
    @MockBean private EmailService emailService;

    @Test
    void registerVerifyLoginBrowseCartAndCheckout() throws Exception {
        String email = "integration-test@alodra.test";

        // 1. Register — creates an unverified account and "sends" an OTP.
        mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"%s\",\"password\":\"correct-horse-battery\"}".formatted(email)))
                .andExpect(status().isCreated());

        // 2. Capture the OTP the (mocked) EmailService was asked to send.
        ArgumentCaptor<String> otpCaptor = ArgumentCaptor.forClass(String.class);
        verify(emailService).sendOtpEmail(eq(email), otpCaptor.capture());
        String otp = otpCaptor.getValue();

        // 3. Verify with that real OTP — this is what actually logs the user in.
        MvcResult verifyResult = mockMvc.perform(post("/api/v1/auth/verify-email")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"%s\",\"otp\":\"%s\"}".formatted(email, otp)))
                .andExpect(status().isOk())
                .andReturn();

        String accessToken = objectMapper.readTree(verifyResult.getResponse().getContentAsString())
                .get("accessToken").asText();

        // 4. Browse the catalog — seeded by Flyway's V2 migration, proving the full
        //    migration chain actually ran cleanly against a fresh database.
        MvcResult productsResult = mockMvc.perform(get("/api/v1/products").param("size", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").isNotEmpty())
                .andReturn();

        String productId = objectMapper.readTree(productsResult.getResponse().getContentAsString())
                .get("content").get(0).get("id").asText();

        // 5. Add it to the cart.
        mockMvc.perform(post("/api/v1/cart/items")
                        .header("Authorization", "Bearer " + accessToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"productId\":\"%s\",\"quantity\":2}".formatted(productId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalItems").value(2));

        // 6. Checkout — this is the real stock-deduction, price-recalculation,
        //    cart-clearing transaction, against a real database, not a mock.
        mockMvc.perform(post("/api/v1/orders/checkout")
                        .header("Authorization", "Bearer " + accessToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"shippingAddress":{"recipientName":"Integration Test","phone":"9999999999",
                                "line1":"221B Baker St","city":"Mumbai","state":"MH","postalCode":"400001","country":"IN"}}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PENDING_PAYMENT"));

        // 7. Cart should now be empty — checkout clears it as part of the same transaction.
        mockMvc.perform(get("/api/v1/cart").header("Authorization", "Bearer " + accessToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalItems").value(0));
    }

    @Test
    void loginWithWrongPasswordIsRejectedAndCorrectPasswordStillWorksAfter() throws Exception {
        String email = "wrongpass-test@alodra.test";
        mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"%s\",\"password\":\"correct-horse-battery\"}".formatted(email)))
                .andExpect(status().isCreated());

        ArgumentCaptor<String> otpCaptor = ArgumentCaptor.forClass(String.class);
        verify(emailService).sendOtpEmail(eq(email), otpCaptor.capture());
        mockMvc.perform(post("/api/v1/auth/verify-email")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"%s\",\"otp\":\"%s\"}".formatted(email, otpCaptor.getValue())));

        // Wrong password — real BCrypt check against a real stored hash, not a mock.
        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"%s\",\"password\":\"totally-wrong-password\"}".formatted(email)))
                .andExpect(status().isBadRequest());

        // Correct password still works — confirms the failed attempt above didn't corrupt state.
        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"%s\",\"password\":\"correct-horse-battery\"}".formatted(email)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").exists());
    }
}
