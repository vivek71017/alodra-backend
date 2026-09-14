package com.alodra.service;

import com.alodra.dto.AuthDto;
import com.alodra.entity.RefreshToken;
import com.alodra.entity.User;
import com.alodra.enums.Role;
import com.alodra.repository.RefreshTokenRepository;
import com.alodra.repository.UserRepository;
import com.alodra.security.GoogleTokenVerifier;
import com.alodra.util.HashUtil;
import com.alodra.util.PhoneNormalizer;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class AuthService {

    private static final int MAX_FAILED_ATTEMPTS = 5;
    private static final Duration LOCKOUT_DURATION = Duration.ofMinutes(15);
    private static final Duration RESET_TOKEN_TTL = Duration.ofMinutes(30);
    private static final Duration OTP_TTL = Duration.ofMinutes(10);
    private static final int MAX_OTP_ATTEMPTS = 5;

    private static final String REFRESH_COOKIE_NAME = "refresh_token";
    private static final String REFRESH_COOKIE_PATH = "/api/v1/auth";

    private static final String GENERIC_LOGIN_ERROR =
            "Invalid email or password";

    private final UserRepository userRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final EmailService emailService;
    private final PhoneOtpService phoneOtpService;
    private final AuthSettingsService authSettingsService;
    private final GoogleTokenVerifier googleTokenVerifier;

    @Value("${app.jwt.refresh-token-ttl-days}")
    private long refreshTtlDays;

    @Value("${app.cookie.secure:true}")
    private boolean secureCookies;


    // ============================================================
    // REGISTER
    // ============================================================

    @Transactional
    public AuthDto.RegisterResponse register(AuthDto.RegisterRequest req) {

        // Registration uses the email/password authentication method.
        requireEnabled(
                authSettingsService.isEmailPasswordEnabled(),
                "Email/password login is currently disabled"
        );

        /*
         * Always normalize the email before doing anything with it.
         *
         * Example:
         *   " Test@Email.com " -> "test@email.com"
         */
        String email = normalizeEmail(req.email());

        /*
         * Check whether an account already exists.
         *
         * IMPORTANT:
         *
         * Previously the code rejected every existing email:
         *
         *   existsByEmail(...) -> 400
         *
         * That meant an unfinished registration could never request
         * another OTP.
         *
         * Now:
         *
         *   Existing + verified     -> reject
         *   Existing + unverified   -> resend OTP
         *   New                     -> create account + OTP
         */
        Optional<User> existingUser = userRepository.findByEmail(email);

        if (existingUser.isPresent()) {

            User user = existingUser.get();

            /*
             * The account is already completely registered and verified.
             *
             * Keep the generic response so we don't expose account
             * existence unnecessarily.
             */
            if (user.isEmailVerified()) {
                throw new IllegalArgumentException(
                        "An account with this email already exists. Please log in or use a different email address."
                );
            }

            /*
             * Existing account is NOT verified.
             *
             * This is most likely an abandoned/unfinished registration.
             *
             * Do NOT overwrite:
             *   - first name
             *   - last name
             *   - password
             *
             * Only issue a fresh OTP.
             */
            issueOtp(user);
            userRepository.save(user);

            return new AuthDto.RegisterResponse(
                    "Account created. Check your email for a 6-digit verification code."
            );
        }

        /*
         * No account exists.
         *
         * Create a completely new CUSTOMER account.
         */
        User user = new User();

        user.setFirstName(req.firstName().trim());
        user.setLastName(req.lastName().trim());
        user.setEmail(email);
        user.setPasswordHash(
                passwordEncoder.encode(req.password())
        );
        user.setRole(Role.CUSTOMER);
        user.setEmailVerified(false);

        /*
         * Generate and send the email verification OTP.
         */
        issueOtp(user);

        /*
         * Persist the account after the OTP state has been prepared.
         */
        userRepository.save(user);

        return new AuthDto.RegisterResponse(
                "Account created. Check your email for a 6-digit verification code."
        );
    }


    // ============================================================
    // VERIFY EMAIL
    // ============================================================

    @Transactional
    public AuthDto.AccessTokenResponse verifyEmail(
            AuthDto.VerifyEmailRequest req,
            HttpServletResponse response
    ) {

        // Email OTP verification must be enabled.
        requireEnabled(
                authSettingsService.isEmailOtpEnabled(),
                "Email OTP verification is currently disabled"
        );

        String email = normalizeEmail(req.email());

        User user = userRepository.findByEmail(email)
                .orElseThrow(() ->
                        new IllegalArgumentException(
                                "Invalid or expired code"
                        )
                );

        /*
         * Prevent verifying an account that is already verified.
         */
        if (user.isEmailVerified()) {
            throw new IllegalArgumentException(
                    "This account is already verified — try logging in"
            );
        }

        /*
         * Make sure an OTP exists and has not expired.
         */
        if (
                user.getOtpHash() == null
                        || user.getOtpExpiresAt() == null
                        || user.getOtpExpiresAt().isBefore(Instant.now())
        ) {
            throw new IllegalArgumentException(
                    "Code expired — request a new one"
            );
        }

        /*
         * Stop unlimited OTP attempts.
         */
        if (user.getOtpAttempts() >= MAX_OTP_ATTEMPTS) {
            throw new IllegalArgumentException(
                    "Too many incorrect attempts — request a new code"
            );
        }

        /*
         * Compare the SHA-256 hash of the supplied OTP with the
         * stored hash.
         */
        if (!user.getOtpHash().equals(sha256Hex(req.otp()))) {

            user.setOtpAttempts(
                    user.getOtpAttempts() + 1
            );

            userRepository.save(user);

            throw new IllegalArgumentException(
                    "Invalid or expired code"
            );
        }

        /*
         * OTP is correct.
         *
         * Mark email as verified and clear the OTP.
         */
        user.setEmailVerified(true);
        user.setOtpHash(null);
        user.setOtpExpiresAt(null);
        user.setOtpAttempts(0);

        userRepository.save(user);

        /*
         * Immediately authenticate the user after successful
         * verification.
         */
        return issueTokens(user, response);
    }


    // ============================================================
    // RESEND EMAIL OTP
    // ============================================================

    @Transactional
    public void resendOtp(AuthDto.ResendOtpRequest req) {

        /*
         * Keep the existing no-enumeration behavior.
         *
         * If email OTP is disabled, simply do nothing.
         */
        if (!authSettingsService.isEmailOtpEnabled()) {
            return;
        }

        String email = normalizeEmail(req.email());

        userRepository.findByEmail(email)
                .filter(user -> !user.isEmailVerified())
                .ifPresent(user -> {

                    issueOtp(user);

                    userRepository.save(user);
                });
    }


    // ============================================================
    // ISSUE EMAIL OTP
    // ============================================================

    private void issueOtp(User user) {

        /*
         * Generate a cryptographically secure 6-digit OTP.
         */
        String otp = String.format(
                "%06d",
                new SecureRandom().nextInt(1_000_000)
        );

        /*
         * Never store the raw OTP.
         */
        user.setOtpHash(
                sha256Hex(otp)
        );

        /*
         * OTP is valid for 10 minutes.
         */
        user.setOtpExpiresAt(
                Instant.now().plus(OTP_TTL)
        );

        /*
         * Reset failed-attempt counter whenever a new OTP is issued.
         */
        user.setOtpAttempts(0);

        /*
         * Send the raw OTP only through email.
         */
        emailService.sendOtpEmail(
                user.getEmail(),
                otp
        );
    }


    // ============================================================
    // LOGIN
    // ============================================================

    @Transactional
    public AuthDto.AccessTokenResponse login(
            AuthDto.LoginRequest req,
            HttpServletResponse response
    ) {

        requireEnabled(
                authSettingsService.isEmailPasswordEnabled(),
                "Email/password login is currently disabled"
        );

        String email = normalizeEmail(req.email());

        User user = userRepository.findByEmail(email)
                .orElseThrow(() ->
                        new IllegalArgumentException(
                                GENERIC_LOGIN_ERROR
                        )
                );

        /*
         * Check account lockout.
         */
        if (user.isLocked()) {
            throw new IllegalArgumentException(
                    "Account temporarily locked due to repeated failed attempts. Try again later."
            );
        }

        /*
         * Phone-only / Google-only accounts may not have a password.
         *
         * Return the same generic login error instead of revealing
         * the authentication method.
         */
        if (user.getPasswordHash() == null) {

            registerFailedAttempt(user);

            throw new IllegalArgumentException(
                    GENERIC_LOGIN_ERROR
            );
        }

        /*
         * Verify password.
         */
        if (!passwordEncoder.matches(
                req.password(),
                user.getPasswordHash()
        )) {

            registerFailedAttempt(user);

            throw new IllegalArgumentException(
                    GENERIC_LOGIN_ERROR
            );
        }

        /*
         * Account must be enabled.
         */
        if (!user.isEnabled()) {
            throw new IllegalArgumentException(
                    "This account has been disabled"
            );
        }

        /*
         * Email/password accounts must verify email before login.
         */
        if (!user.isEmailVerified()) {
            throw new IllegalArgumentException(
                    "Please verify your email before logging in"
            );
        }

        /*
         * Successful login resets failed-attempt state.
         */
        user.setFailedLoginAttempts(0);
        user.setLockedUntil(null);

        userRepository.save(user);

        return issueTokens(user, response);
    }


    // ============================================================
    // REFRESH TOKEN
    // ============================================================

    @Transactional
    public AuthDto.AccessTokenResponse refresh(
            HttpServletRequest request,
            HttpServletResponse response
    ) {

        String rawToken = readCookie(
                request,
                REFRESH_COOKIE_NAME
        ).orElseThrow(() ->
                new IllegalArgumentException(
                        "Missing refresh token"
                )
        );

        String hash = sha256Hex(rawToken);

        RefreshToken stored =
                refreshTokenRepository.findByTokenHash(hash)
                        .orElseThrow(() ->
                                new IllegalArgumentException(
                                        "Invalid or expired refresh token"
                                )
                        );

        /*
         * Check expiration/revocation.
         */
        if (!stored.isValid()) {
            throw new IllegalArgumentException(
                    "Invalid or expired refresh token"
            );
        }

        /*
         * Refresh token rotation.
         *
         * Every refresh token is single-use.
         */
        stored.setRevoked(true);
        refreshTokenRepository.save(stored);

        User user = userRepository.findById(
                        stored.getUserId()
                )
                .orElseThrow(() ->
                        new IllegalArgumentException(
                                "Invalid or expired refresh token"
                        )
                );

        return issueTokens(user, response);
    }


    // ============================================================
    // LOGOUT
    // ============================================================

    @Transactional
    public void logout(
            HttpServletRequest request,
            HttpServletResponse response
    ) {

        /*
         * Revoke the refresh token if one exists.
         */
        readCookie(
                request,
                REFRESH_COOKIE_NAME
        ).ifPresent(rawToken -> {

            String hash = sha256Hex(rawToken);

            refreshTokenRepository
                    .findByTokenHash(hash)
                    .ifPresent(token -> {

                        token.setRevoked(true);

                        refreshTokenRepository.save(token);
                    });
        });

        /*
         * Remove the browser refresh cookie.
         */
        clearRefreshCookie(response);
    }


    // ============================================================
    // FORGOT PASSWORD
    // ============================================================

    @Transactional
    public void forgotPassword(
            AuthDto.ForgotPasswordRequest req
    ) {

        String email = normalizeEmail(req.email());

        Optional<User> maybeUser =
                userRepository.findByEmail(email);

        /*
         * Deliberately do not tell the caller whether the account
         * exists.
         */
        maybeUser.ifPresent(
                this::issuePasswordResetToken
        );
    }


    // ============================================================
    // ADMIN PASSWORD RESET
    // ============================================================

    @Transactional
    public void adminTriggerPasswordReset(
            UUID customerId
    ) {

        User user = userRepository.findById(customerId)
                .orElseThrow(() ->
                        new IllegalArgumentException(
                                "Customer not found"
                        )
                );

        /*
         * Phone-only users don't have an email/password credential.
         */
        if (user.getEmail() == null) {
            throw new IllegalArgumentException(
                    "This customer signs in with a phone number and has no password to reset"
            );
        }

        issuePasswordResetToken(user);
    }


    // ============================================================
    // ISSUE PASSWORD RESET TOKEN
    // ============================================================

    private void issuePasswordResetToken(User user) {

        String rawToken = generateSecureToken();

        /*
         * Store only the hash.
         */
        user.setResetTokenHash(
                sha256Hex(rawToken)
        );

        user.setResetTokenExpiresAt(
                Instant.now().plus(RESET_TOKEN_TTL)
        );

        userRepository.save(user);

        /*
         * Send raw reset token through email.
         */
        emailService.sendPasswordResetEmail(
                user.getEmail(),
                rawToken
        );
    }


    // ============================================================
    // FORCE LOGOUT
    // ============================================================

    @Transactional
    public int forceLogout(
            UUID customerId
    ) {

        if (!userRepository.existsById(customerId)) {
            throw new IllegalArgumentException(
                    "Customer not found"
            );
        }

        /*
         * Revoke all active refresh sessions.
         */
        return refreshTokenRepository.revokeAllForUser(
                customerId
        );
    }


    // ============================================================
    // RESET PASSWORD
    // ============================================================

    @Transactional
    public void resetPassword(
            AuthDto.ResetPasswordRequest req
    ) {

        String hash = sha256Hex(req.token());

        User user =
                userRepository.findByResetTokenHash(hash)
                        .filter(u ->
                                u.getResetTokenExpiresAt() != null
                                        && u.getResetTokenExpiresAt()
                                        .isAfter(Instant.now())
                        )
                        .orElseThrow(() ->
                                new IllegalArgumentException(
                                        "Invalid or expired reset token"
                                )
                        );

        /*
         * Set the new password.
         */
        user.setPasswordHash(
                passwordEncoder.encode(
                        req.newPassword()
                )
        );

        /*
         * Clear reset state.
         */
        user.setResetTokenHash(null);
        user.setResetTokenExpiresAt(null);

        /*
         * Reset login lockout state.
         */
        user.setFailedLoginAttempts(0);
        user.setLockedUntil(null);

        userRepository.save(user);
    }


    // ============================================================
    // CHANGE PASSWORD
    // ============================================================

    @Transactional
    public void changePassword(
            UUID userId,
            AuthDto.ChangePasswordRequest req
    ) {

        User user = userRepository.findById(userId)
                .orElseThrow(() ->
                        new IllegalArgumentException(
                                "User not found"
                        )
                );

        /*
         * Phone-only / Google-only accounts may not have a password.
         */
        if (user.getPasswordHash() == null) {
            throw new IllegalArgumentException(
                    "This account signs in with a phone number and doesn't have a password to change"
            );
        }

        /*
         * Verify current password.
         */
        if (!passwordEncoder.matches(
                req.currentPassword(),
                user.getPasswordHash()
        )) {
            throw new IllegalArgumentException(
                    "Current password is incorrect"
            );
        }

        /*
         * Store new password hash.
         */
        user.setPasswordHash(
                passwordEncoder.encode(
                        req.newPassword()
                )
        );

        userRepository.save(user);
    }


    // ============================================================
    // SEND PHONE OTP
    // ============================================================

    public AuthDto.SendOtpResponse sendPhoneOtp(
            AuthDto.SendOtpRequest req
    ) {

        requireEnabled(
                authSettingsService.isPhoneOtpEnabled(),
                "Phone OTP login is currently disabled"
        );

        String normalizedPhone =
                PhoneNormalizer.normalize(
                        req.phone()
                );

        if (normalizedPhone == null) {
            throw new IllegalArgumentException(
                    "Please enter a valid phone number"
            );
        }

        try {

            phoneOtpService.sendOtp(
                    normalizedPhone
            );

        } catch (
                PhoneOtpService.RedisUnavailableException e
        ) {

            throw new IllegalStateException(
                    "Could not send code right now — please try again shortly"
            );
        }

        return new AuthDto.SendOtpResponse(
                "If that number is valid, a code has been sent."
        );
    }


    // ============================================================
    // VERIFY PHONE OTP
    // ============================================================

    @Transactional
    public AuthDto.AccessTokenResponse verifyPhoneOtp(
            AuthDto.VerifyOtpRequest req,
            HttpServletResponse response
    ) {

        requireEnabled(
                authSettingsService.isPhoneOtpEnabled(),
                "Phone OTP login is currently disabled"
        );

        String normalizedPhone =
                PhoneNormalizer.normalize(
                        req.phone()
                );

        if (normalizedPhone == null) {
            throw new IllegalArgumentException(
                    "Please enter a valid phone number"
            );
        }

        PhoneOtpService.VerifyResult result;

        try {

            result = phoneOtpService.verifyOtp(
                    normalizedPhone,
                    req.otp()
            );

        } catch (
                PhoneOtpService.RedisUnavailableException e
        ) {

            throw new IllegalStateException(
                    "Could not verify code right now — please try again shortly"
            );
        }

        /*
         * Keep wrong/expired/too-many-attempts response generic.
         */
        if (
                result
                        != PhoneOtpService.VerifyResult.SUCCESS
        ) {

            throw new IllegalArgumentException(
                    "Invalid or expired code"
            );
        }

        /*
         * Find existing phone account or create a new CUSTOMER.
         */
        User user =
                userRepository.findByPhone(normalizedPhone)
                        .orElseGet(() -> {

                            User newUser = new User();

                            newUser.setPhone(
                                    normalizedPhone
                            );

                            /*
                             * Never take role from client input.
                             */
                            newUser.setRole(
                                    Role.CUSTOMER
                            );

                            newUser.setEnabled(true);

                            /*
                             * Phone OTP itself verifies control
                             * of the phone number.
                             */
                            newUser.setEmailVerified(true);

                            return userRepository.save(
                                    newUser
                            );
                        });

        if (!user.isEnabled()) {
            throw new IllegalArgumentException(
                    "This account has been disabled"
            );
        }

        return issueTokens(
                user,
                response
        );
    }


    // ============================================================
    // GOOGLE LOGIN / SIGNUP
    // ============================================================

    @Transactional
    public AuthDto.AccessTokenResponse googleLogin(
            AuthDto.GoogleLoginRequest req,
            HttpServletResponse response
    ) {

        requireEnabled(
                authSettingsService.isGoogleEnabled(),
                "Google Sign-In is currently disabled"
        );

        /*
         * Verify the Google ID token SERVER-SIDE.
         *
         * Never trust email/subject supplied directly by the frontend.
         */
        GoogleTokenVerifier.GoogleIdentity identity =
                googleTokenVerifier.verify(
                        req.idToken()
                ).orElseThrow(() ->
                        new IllegalArgumentException(
                                "Invalid Google sign-in"
                        )
                );

        /*
         * Google must report the email as verified.
         */
        if (
                !identity.emailVerified()
                        || identity.email() == null
                        || identity.email().isBlank()
        ) {

            throw new IllegalArgumentException(
                    "Invalid Google sign-in"
            );
        }

        /*
         * First try the immutable Google subject ID.
         *
         * If not found, try matching the verified Google email.
         */
        User user =
                userRepository
                        .findByGoogleSubjectId(
                                identity.subject()
                        )
                        .orElseGet(() ->
                                findOrCreateByGoogleEmail(
                                        identity
                                )
                        );

        if (!user.isEnabled()) {
            throw new IllegalArgumentException(
                    "This account has been disabled"
            );
        }

        return issueTokens(
                user,
                response
        );
    }


    // ============================================================
    // FIND OR CREATE GOOGLE ACCOUNT
    // ============================================================

    private User findOrCreateByGoogleEmail(
            GoogleTokenVerifier.GoogleIdentity identity
    ) {

        String email =
                normalizeEmail(
                        identity.email()
                );

        /*
         * If a local account already has this verified email,
         * link Google to that account.
         */
        return userRepository.findByEmail(email)
                .map(existing ->
                        linkGoogleToExistingUser(
                                existing,
                                identity
                        )
                )
                .orElseGet(() -> {

                    /*
                     * No local account exists.
                     *
                     * Create CUSTOMER account.
                     */
                    User newUser = new User();

                    newUser.setFirstName(
                            identity.firstName()
                    );

                    newUser.setLastName(
                            identity.lastName()
                    );

                    newUser.setEmail(email);

                    newUser.setRole(
                            Role.CUSTOMER
                    );

                    newUser.setEnabled(true);

                    /*
                     * Google already verified the email.
                     */
                    newUser.setEmailVerified(true);

                    /*
                     * Google account doesn't require a local
                     * password.
                     */
                    newUser.setGoogleSubjectId(
                            identity.subject()
                    );

                    return userRepository.save(
                            newUser
                    );
                });
    }


    // ============================================================
    // LINK GOOGLE TO EXISTING ACCOUNT
    // ============================================================

    private User linkGoogleToExistingUser(
            User existing,
            GoogleTokenVerifier.GoogleIdentity identity
    ) {

        /*
         * Existing account is still unverified.
         *
         * Google has independently verified control of the
         * same email address.
         *
         * Therefore this abandoned registration can be
         * completed by Google.
         *
         * IMPORTANT:
         *
         * Clear the old password and OTP state first.
         * Otherwise the previous unverified registration
         * could retain a working password.
         */
        if (!existing.isEmailVerified()) {

            existing.setPasswordHash(null);

            existing.setOtpHash(null);

            existing.setOtpExpiresAt(null);

            existing.setOtpAttempts(0);

            existing.setResetTokenHash(null);

            existing.setResetTokenExpiresAt(null);

            existing.setFailedLoginAttempts(0);

            existing.setLockedUntil(null);

            existing.setEmailVerified(true);
        }

        /*
         * Fill missing first name from Google.
         */
        if (
                (existing.getFirstName() == null
                        || existing.getFirstName().isBlank())
                        && identity.firstName() != null
                        && !identity.firstName().isBlank()
        ) {

            existing.setFirstName(
                    identity.firstName()
            );
        }

        /*
         * Fill missing last name from Google.
         */
        if (
                (existing.getLastName() == null
                        || existing.getLastName().isBlank())
                        && identity.lastName() != null
                        && !identity.lastName().isBlank()
        ) {

            existing.setLastName(
                    identity.lastName()
            );
        }

        /*
         * Store Google's immutable subject ID.
         */
        existing.setGoogleSubjectId(
                identity.subject()
        );

        return userRepository.save(
                existing
        );
    }


    // ============================================================
    // AUTH METHOD CHECK
    // ============================================================

    private void requireEnabled(
            boolean enabled,
            String message
    ) {

        if (!enabled) {
            throw new IllegalArgumentException(
                    message
            );
        }
    }


    // ============================================================
    // FAILED LOGIN ATTEMPT / LOCKOUT
    // ============================================================

    private void registerFailedAttempt(
            User user
    ) {

        int attempts =
                user.getFailedLoginAttempts() + 1;

        user.setFailedLoginAttempts(
                attempts
        );

        if (attempts >= MAX_FAILED_ATTEMPTS) {

            user.setLockedUntil(
                    Instant.now()
                            .plus(LOCKOUT_DURATION)
            );
        }

        userRepository.save(user);
    }


    // ============================================================
    // ISSUE ACCESS + REFRESH TOKENS
    // ============================================================

    private AuthDto.AccessTokenResponse issueTokens(
            User user,
            HttpServletResponse response
    ) {

        /*
         * Short-lived access token.
         */
        String accessToken =
                jwtService.issueAccessToken(
                        user.getId(),
                        user.getRole().name()
                );

        /*
         * Generate secure refresh token.
         */
        String rawRefresh =
                generateSecureToken();

        RefreshToken refreshToken =
                new RefreshToken();

        refreshToken.setUserId(
                user.getId()
        );

        /*
         * Store only the hash.
         */
        refreshToken.setTokenHash(
                sha256Hex(rawRefresh)
        );

        refreshToken.setExpiresAt(
                Instant.now().plus(
                        Duration.ofDays(
                                refreshTtlDays
                        )
                )
        );

        refreshTokenRepository.save(
                refreshToken
        );

        /*
         * HttpOnly refresh cookie.
         */
        ResponseCookie cookie =
                ResponseCookie
                        .from(
                                REFRESH_COOKIE_NAME,
                                rawRefresh
                        )
                        .httpOnly(true)
                        .secure(secureCookies)
                        .sameSite("Strict")
                        .path(REFRESH_COOKIE_PATH)
                        .maxAge(
                                Duration.ofDays(
                                        refreshTtlDays
                                )
                        )
                        .build();

        response.addHeader(
                HttpHeaders.SET_COOKIE,
                cookie.toString()
        );

        return new AuthDto.AccessTokenResponse(
                accessToken,
                Duration.ofMinutes(15).toSeconds(),
                user.getRole().name(),
                user.getId()
        );
    }


    // ============================================================
    // CLEAR REFRESH COOKIE
    // ============================================================

    private void clearRefreshCookie(
            HttpServletResponse response
    ) {

        ResponseCookie cookie =
                ResponseCookie
                        .from(
                                REFRESH_COOKIE_NAME,
                                ""
                        )
                        .httpOnly(true)
                        .secure(secureCookies)
                        .sameSite("Strict")
                        .path(REFRESH_COOKIE_PATH)
                        .maxAge(0)
                        .build();

        response.addHeader(
                HttpHeaders.SET_COOKIE,
                cookie.toString()
        );
    }


    // ============================================================
    // READ COOKIE
    // ============================================================

    private Optional<String> readCookie(
            HttpServletRequest request,
            String name
    ) {

        if (request.getCookies() == null) {
            return Optional.empty();
        }

        for (Cookie cookie : request.getCookies()) {

            if (name.equals(cookie.getName())) {
                return Optional.of(
                        cookie.getValue()
                );
            }
        }

        return Optional.empty();
    }


    // ============================================================
    // NORMALIZE EMAIL
    // ============================================================

    private String normalizeEmail(
            String email
    ) {

        if (email == null) {
            return "";
        }

        return email
                .trim()
                .toLowerCase();
    }


    // ============================================================
    // SECURE RANDOM TOKEN
    // ============================================================

    private String generateSecureToken() {

        byte[] bytes =
                new byte[32];

        new SecureRandom()
                .nextBytes(bytes);

        return Base64
                .getUrlEncoder()
                .withoutPadding()
                .encodeToString(bytes);
    }


    // ============================================================
    // SHA-256
    // ============================================================

    private String sha256Hex(
            String value
    ) {

        return HashUtil.sha256Hex(value);
    }
}