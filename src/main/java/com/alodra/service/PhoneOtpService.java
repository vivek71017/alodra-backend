package com.alodra.service;

import com.alodra.service.SmsService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.security.SecureRandom;
import java.time.Duration;

import com.alodra.util.HashUtil;
import com.alodra.config.RateLimitFilter;

/**
 * Redis-backed OTP for the phone-login flow — deliberately separate from AuthService's
 * existing DB-backed email-verification OTP (different storage, different TTL, different
 * purpose; see the audit follow-up's "keep the two OTP mechanisms separate" instruction).
 * Reuses the same hashing (HashUtil.sha256Hex) and SecureRandom-based generation pattern
 * as the existing email OTP, and the same StringRedisTemplate bean RateLimitFilter
 * already uses — no new Redis client, no new hashing algorithm.
 *
 * Unlike RateLimitFilter (fails OPEN on Redis errors, because a rate limit briefly not
 * applying is a much smaller problem than auth breaking), this fails CLOSED: if Redis is
 * unreachable, OTP send/verify both fail with a generic server error rather than ever
 * silently treating a request as verified or skipping the check.
 */
@Service
public class PhoneOtpService {

    private static final String OTP_KEY_PREFIX = "otp:phone:";
    private static final String COOLDOWN_KEY_PREFIX = "otp:cooldown:";
    private static final String ATTEMPTS_FIELD = "attempts";
    private static final String HASH_FIELD = "hash";

    private final StringRedisTemplate redisTemplate;
    private final SmsService smsService;
    private final Duration otpTtl;
    private final Duration resendCooldown;
    private final int maxAttempts;

    public PhoneOtpService(
            StringRedisTemplate redisTemplate,
            SmsService smsService,
            @Value("${app.otp.phone.ttl-minutes:5}") long ttlMinutes,
            @Value("${app.otp.phone.resend-cooldown-seconds:60}") long resendCooldownSeconds,
            @Value("${app.otp.phone.max-attempts:5}") int maxAttempts
    ) {
        this.redisTemplate = redisTemplate;
        this.smsService = smsService;
        this.otpTtl = Duration.ofMinutes(ttlMinutes);
        this.resendCooldown = Duration.ofSeconds(resendCooldownSeconds);
        this.maxAttempts = maxAttempts;
    }

    public static final class RedisUnavailableException extends RuntimeException {
        RedisUnavailableException(Throwable cause) {
            super("Could not reach OTP storage", cause);
        }
    }

    /**
     * Generates, stores (hashed), and sends a new OTP for the given already-normalized
     * phone number. Silently replaces any existing pending OTP for that phone (a resend
     * invalidates the previous code, matching how the existing email OTP's resendOtp
     * behaves). Enforces the resend cooldown itself — callers don't need to.
     *
     * @throws IllegalStateException     if the resend cooldown hasn't elapsed yet
     * @throws RedisUnavailableException if Redis can't be reached — callers must map
     *                                   this to a generic 503, never proceed as if an
     *                                   OTP was sent
     */
    public void sendOtp(String normalizedPhone) {
        String cooldownKey = COOLDOWN_KEY_PREFIX + normalizedPhone;
        try {
            Boolean cooldownSet = redisTemplate.opsForValue()
                    .setIfAbsent(cooldownKey, "1", resendCooldown);
            if (Boolean.FALSE.equals(cooldownSet)) {
                throw new IllegalStateException("Please wait before requesting another code");
            }

            String otp = String.format("%06d", new SecureRandom().nextInt(1_000_000));
            String otpKey = OTP_KEY_PREFIX + normalizedPhone;
            redisTemplate.opsForHash().put(otpKey, HASH_FIELD, HashUtil.sha256Hex(otp));
            redisTemplate.opsForHash().put(otpKey, ATTEMPTS_FIELD, "0");
            redisTemplate.expire(otpKey, otpTtl);

            smsService.sendOtp(normalizedPhone, otp);
        } catch (IllegalStateException e) {
            throw e; // cooldown — a real, user-facing validation error, not an infra failure
        } catch (Exception e) {
            throw new RedisUnavailableException(e);
        }
    }

    public enum VerifyResult { SUCCESS, INVALID_OR_EXPIRED, TOO_MANY_ATTEMPTS }

    /**
     * Verifies the supplied OTP against the stored hash. On success, the OTP is deleted
     * immediately (single-use — a second verify attempt with the same code, even if
     * correct, gets INVALID_OR_EXPIRED because the key is already gone). On failure,
     * increments the attempt counter; once maxAttempts is reached the OTP is deleted
     * outright (no more guesses, even if the caller keeps sending the right cooldown-
     * exempt requests).
     *
     * @throws RedisUnavailableException if Redis can't be reached — callers must fail
     *                                   the login attempt, never treat this as verified
     */
    public VerifyResult verifyOtp(String normalizedPhone, String suppliedOtp) {
        String otpKey = OTP_KEY_PREFIX + normalizedPhone;
        try {
            var entries = redisTemplate.<String, String>opsForHash().entries(otpKey);
            if (entries.isEmpty()) {
                return VerifyResult.INVALID_OR_EXPIRED;
            }

            int attempts = Integer.parseInt(entries.getOrDefault(ATTEMPTS_FIELD, "0"));
            if (attempts >= maxAttempts) {
                redisTemplate.delete(otpKey);
                return VerifyResult.TOO_MANY_ATTEMPTS;
            }

            String storedHash = entries.get(HASH_FIELD);
            if (storedHash == null || !constantTimeEquals(storedHash, HashUtil.sha256Hex(suppliedOtp))) {
                redisTemplate.opsForHash().put(otpKey, ATTEMPTS_FIELD, String.valueOf(attempts + 1));
                return VerifyResult.INVALID_OR_EXPIRED;
            }

            // Single-use: delete on success so a replayed correct code can't authenticate twice.
            redisTemplate.delete(otpKey);
            return VerifyResult.SUCCESS;
        } catch (Exception e) {
            throw new RedisUnavailableException(e);
        }
    }

    private boolean constantTimeEquals(String a, String b) {
        return java.security.MessageDigest.isEqual(
                a.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                b.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
}
