package com.alodra.auth;

import com.alodra.service.SmsService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.alodra.util.HashUtil;
import com.alodra.service.PhoneOtpService;

@ExtendWith(MockitoExtension.class)
class PhoneOtpServiceTest {

    @Mock private StringRedisTemplate redisTemplate;
    @Mock private ValueOperations<String, String> valueOperations;
    @Mock private HashOperations<String, String, String> hashOperations;
    @Mock private SmsService smsService;

    private PhoneOtpService phoneOtpService;
    private final String phone = "+919876543210";

    @BeforeEach
    void setUp() {
        phoneOtpService = new PhoneOtpService(redisTemplate, smsService, 5, 60, 5);
    }

    @Test
    void sendOtpStoresOnlyAHashNeverThePlaintextCode() {
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.setIfAbsent(eq("otp:cooldown:" + phone), eq("1"), any())).thenReturn(true);
        when(redisTemplate.<String, String>opsForHash()).thenReturn(hashOperations);

        phoneOtpService.sendOtp(phone);

        var otpCaptor = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(smsService).sendOtp(eq(phone), otpCaptor.capture());
        String rawOtp = otpCaptor.getValue();
        assertThat(rawOtp).matches("\\d{6}");

        verify(hashOperations).put(eq("otp:phone:" + phone), eq("hash"), argThatIsNotEqualTo(rawOtp));
        verify(redisTemplate).expire(eq("otp:phone:" + phone), any());
    }

    private String argThatIsNotEqualTo(String rawOtp) {
        return org.mockito.ArgumentMatchers.argThat(stored -> stored != null && !stored.equals(rawOtp));
    }

    @Test
    void sendOtpRespectsResendCooldown() {
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.setIfAbsent(eq("otp:cooldown:" + phone), eq("1"), any())).thenReturn(false);

        assertThatThrownBy(() -> phoneOtpService.sendOtp(phone))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("wait");
    }

    @Test
    void sendOtpFailsClosedWhenRedisIsUnavailable() {
        when(redisTemplate.opsForValue()).thenThrow(new RuntimeException("connection refused"));

        assertThatThrownBy(() -> phoneOtpService.sendOtp(phone))
                .isInstanceOf(PhoneOtpService.RedisUnavailableException.class);
        // Critically: SmsService must never be called if we couldn't first persist the OTP.
        verify(smsService, org.mockito.Mockito.never()).sendOtp(anyString(), anyString());
    }

    @Test
    void verifyOtpFailsClosedWhenRedisIsUnavailable() {
        when(redisTemplate.<String, String>opsForHash()).thenThrow(new RuntimeException("connection refused"));

        assertThatThrownBy(() -> phoneOtpService.verifyOtp(phone, "123456"))
                .isInstanceOf(PhoneOtpService.RedisUnavailableException.class);
    }

    @Test
    void verifyOtpWithNoStoredOtpIsInvalidOrExpired() {
        when(redisTemplate.<String, String>opsForHash()).thenReturn(hashOperations);
        when(hashOperations.entries("otp:phone:" + phone)).thenReturn(Map.of());

        assertThat(phoneOtpService.verifyOtp(phone, "123456"))
                .isEqualTo(PhoneOtpService.VerifyResult.INVALID_OR_EXPIRED);
    }

    @Test
    void verifyOtpWithCorrectCodeSucceedsAndDeletesTheKey() {
        String hash = HashUtil.sha256Hex("482913");
        Map<String, String> stored = new HashMap<>();
        stored.put("hash", hash);
        stored.put("attempts", "0");

        when(redisTemplate.<String, String>opsForHash()).thenReturn(hashOperations);
        when(hashOperations.entries("otp:phone:" + phone)).thenReturn(stored);

        assertThat(phoneOtpService.verifyOtp(phone, "482913")).isEqualTo(PhoneOtpService.VerifyResult.SUCCESS);
        verify(redisTemplate).delete("otp:phone:" + phone);
    }

    @Test
    void verifyOtpWithWrongCodeIncrementsAttemptsAndReturnsInvalid() {
        Map<String, String> stored = new HashMap<>();
        stored.put("hash", HashUtil.sha256Hex("482913"));
        stored.put("attempts", "2");

        when(redisTemplate.<String, String>opsForHash()).thenReturn(hashOperations);
        when(hashOperations.entries("otp:phone:" + phone)).thenReturn(stored);

        assertThat(phoneOtpService.verifyOtp(phone, "000000")).isEqualTo(PhoneOtpService.VerifyResult.INVALID_OR_EXPIRED);
        verify(hashOperations).put("otp:phone:" + phone, "attempts", "3");
        // Must not delete on a failed attempt — the OTP stays usable until expiry/max attempts.
        verify(redisTemplate, org.mockito.Mockito.never()).delete("otp:phone:" + phone);
    }

    @Test
    void verifyOtpAtMaxAttemptsIsRejectedAndDeletesTheOtpEvenWithoutTryingTheCode() {
        Map<String, String> stored = new HashMap<>();
        stored.put("hash", HashUtil.sha256Hex("482913"));
        stored.put("attempts", "5"); // maxAttempts configured as 5 in setUp()

        when(redisTemplate.<String, String>opsForHash()).thenReturn(hashOperations);
        when(hashOperations.entries("otp:phone:" + phone)).thenReturn(stored);

        // Even the CORRECT code is rejected once the attempt cap is hit.
        assertThat(phoneOtpService.verifyOtp(phone, "482913")).isEqualTo(PhoneOtpService.VerifyResult.TOO_MANY_ATTEMPTS);
        verify(redisTemplate).delete("otp:phone:" + phone);
    }

    @Test
    void otpCannotBeVerifiedTwiceWithTheSameCode() {
        // First call: the key exists, verifies successfully, and would be deleted (verified
        // above). This test isolates the second-call behavior: an empty map (as if the key
        // is now gone) must yield INVALID_OR_EXPIRED, not a second SUCCESS.
        when(redisTemplate.<String, String>opsForHash()).thenReturn(hashOperations);
        when(hashOperations.entries("otp:phone:" + phone)).thenReturn(Map.of());

        assertThat(phoneOtpService.verifyOtp(phone, "482913")).isEqualTo(PhoneOtpService.VerifyResult.INVALID_OR_EXPIRED);
    }
}
