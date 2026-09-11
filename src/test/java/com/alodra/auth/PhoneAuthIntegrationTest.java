package com.alodra.auth;

import com.alodra.service.SmsService;
import com.alodra.enums.Role;
import com.alodra.entity.User;
import com.alodra.repository.UserRepository;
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
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.alodra.util.PhoneNormalizer;
import com.alodra.service.PhoneOtpService;
import com.alodra.config.SecurityConfig;

/**
 * Resolves the gap the Phase 6 report flagged: an actual HTTP-level test of
 * send-otp -> verify-otp -> JWT -> authenticated request, not just a unit test of
 * PhoneOtpService in isolation. Uses @MockBean to replace the real SmsService so the
 * test can capture the genuine OTP that was generated and hashed into Redis, without
 * ever enabling app.sms.dev-log-otp (which must stay off even in this test run — the
 * point of mocking SmsService is that we don't need it).
 *
 * REQUIRES DOCKER. Not runnable in this sandbox — written and reviewed, not executed.
 */
@ExtendWith(SpringExtension.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@Testcontainers
class PhoneAuthIntegrationTest {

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
        // Explicitly false — proves the flow works WITHOUT this flag, which is the
        // production configuration. If this test needed dev-log-otp=true to pass,
        // that itself would be a bug worth catching.
        registry.add("app.sms.dev-log-otp", () -> "false");
    }

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private UserRepository userRepository;

    @MockBean private SmsService smsService;

    @Test
    void newPhoneNumberCanSendOtpVerifyAndReachAnAuthenticatedEndpoint() throws Exception {
        String phone = "9876500001"; // bare 10-digit input, exercises PhoneNormalizer too

        mockMvc.perform(post("/api/v1/auth/send-otp")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"phone\":\"%s\"}".formatted(phone)))
                .andExpect(status().isOk());

        ArgumentCaptor<String> otpCaptor = ArgumentCaptor.forClass(String.class);
        verify(smsService).sendOtp(org.mockito.ArgumentMatchers.eq("+919876500001"), otpCaptor.capture());
        String realOtp = otpCaptor.getValue();
        assertThat(realOtp).matches("\\d{6}");

        var verifyResult = mockMvc.perform(post("/api/v1/auth/verify-otp")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"phone\":\"%s\",\"otp\":\"%s\"}".formatted(phone, realOtp)))
                .andExpect(status().isOk())
                .andReturn();

        var json = objectMapper.readTree(verifyResult.getResponse().getContentAsString());
        String accessToken = json.get("accessToken").asText();
        assertThat(json.get("role").asText()).isEqualTo("CUSTOMER"); // never client-influenced

        // The account was actually created, phone-only, no email/password, CUSTOMER role.
        Optional<User> created = userRepository.findByPhone("+919876500001");
        assertThat(created).isPresent();
        assertThat(created.get().getEmail()).isNull();
        assertThat(created.get().getPasswordHash()).isNull();
        assertThat(created.get().getRole()).isEqualTo(Role.CUSTOMER);

        // The issued JWT actually works against a genuinely protected endpoint —
        // NOT /auth/logout, which is deliberately permitAll (cookie-based, doesn't
        // check the Authorization header at all) and would give a false positive here.
        // /api/v1/addresses requires authentication (falls under anyRequest().authenticated()
        // in SecurityConfig, not in the permitAll list) and is trivial to call for a
        // brand-new user (returns their empty address list).
        mockMvc.perform(get("/api/v1/addresses").header("Authorization", "Bearer " + accessToken))
                .andExpect(status().isOk());

        // The same OTP cannot be replayed even immediately after success.
        mockMvc.perform(post("/api/v1/auth/verify-otp")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"phone\":\"%s\",\"otp\":\"%s\"}".formatted(phone, realOtp)))
                .andExpect(status().isBadRequest());

        verifyNoMoreInteractions(smsService);
    }

    @Test
    void existingPhoneUserLogsInWithoutCreatingADuplicateAccount() throws Exception {
        User existing = new User();
        existing.setPhone("+919876500002");
        existing.setRole(Role.CUSTOMER);
        existing.setEnabled(true);
        userRepository.save(existing);

        mockMvc.perform(post("/api/v1/auth/send-otp")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"phone\":\"9876500002\"}"))
                .andExpect(status().isOk());

        ArgumentCaptor<String> otpCaptor = ArgumentCaptor.forClass(String.class);
        verify(smsService).sendOtp(org.mockito.ArgumentMatchers.eq("+919876500002"), otpCaptor.capture());

        mockMvc.perform(post("/api/v1/auth/verify-otp")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"phone\":\"9876500002\",\"otp\":\"%s\"}".formatted(otpCaptor.getValue())))
                .andExpect(status().isOk());

        long matchingUsers = userRepository.findAll().stream()
                .filter(u -> "+919876500002".equals(u.getPhone())).count();
        assertThat(matchingUsers).isEqualTo(1); // no duplicate created
    }

    @Test
    void invalidOtpIsRejectedWithoutCreatingAnAccount() throws Exception {
        mockMvc.perform(post("/api/v1/auth/send-otp")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"phone\":\"9876500003\"}"))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/auth/verify-otp")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"phone\":\"9876500003\",\"otp\":\"000000\"}"))
                .andExpect(status().isBadRequest());

        assertThat(userRepository.findByPhone("+919876500003")).isEmpty();
    }

    @Test
    void malformedPhoneIsRejectedBeforeAnyOtpIsGenerated() throws Exception {
        mockMvc.perform(post("/api/v1/auth/send-otp")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"phone\":\"not-a-phone\"}"))
                .andExpect(status().isBadRequest());

        verifyNoMoreInteractions(smsService); // never reached the SMS layer at all
    }
}
