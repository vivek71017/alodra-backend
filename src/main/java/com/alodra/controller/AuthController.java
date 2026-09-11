package com.alodra.controller;

import com.alodra.enums.AuditAction;
import com.alodra.service.AuditLogService;
import com.alodra.enums.AuditTargetType;
import com.alodra.service.CartService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import com.alodra.dto.AuthDto;
import com.alodra.service.AuthService;
import com.alodra.service.AuthSettingsService;
import com.alodra.security.GoogleTokenVerifier;

@RestController
@RequestMapping("/api/v1/auth")
@RequiredArgsConstructor
public class AuthController {

    private static final String GUEST_HEADER = "X-Guest-Session-Id";

    private final AuthService authService;
    private final CartService cartService;
    private final AuthSettingsService authSettingsService;
    private final AuditLogService auditLogService;

    // ============================================================
    // REGISTER
    // ============================================================

    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    public AuthDto.RegisterResponse register(
            @Valid @RequestBody AuthDto.RegisterRequest request
    ) {
        return authService.register(request);
    }

    // ============================================================
    // VERIFY EMAIL
    // ============================================================

    @PostMapping("/verify-email")
    public AuthDto.AccessTokenResponse verifyEmail(
            @Valid @RequestBody AuthDto.VerifyEmailRequest request,
            @RequestHeader(
                    value = GUEST_HEADER,
                    required = false
            ) String guestSessionId,
            HttpServletResponse response
    ) {
        AuthDto.AccessTokenResponse result =
                authService.verifyEmail(request, response);

        cartService.mergeGuestCartIntoUserCart(
                result.userId(),
                guestSessionId
        );

        return result;
    }

    // ============================================================
    // RESEND EMAIL OTP
    // ============================================================

    @PostMapping("/resend-otp")
    public ResponseEntity<Void> resendOtp(
            @Valid @RequestBody AuthDto.ResendOtpRequest request
    ) {
        authService.resendOtp(request);
        return ResponseEntity.ok().build();
    }

    // ============================================================
    // EMAIL + PASSWORD LOGIN
    // ============================================================

    @PostMapping("/login")
    public AuthDto.AccessTokenResponse login(
            @Valid @RequestBody AuthDto.LoginRequest request,
            @RequestHeader(
                    value = GUEST_HEADER,
                    required = false
            ) String guestSessionId,
            HttpServletResponse response
    ) {
        AuthDto.AccessTokenResponse result =
                authService.login(request, response);

        // Merge guest cart into authenticated user's cart.
        cartService.mergeGuestCartIntoUserCart(
                result.userId(),
                guestSessionId
        );

        // Record successful admin login.
        auditAdminLoginIfApplicable(result);

        return result;
    }

    // ============================================================
    // SEND PHONE OTP
    // ============================================================

    @PostMapping("/send-otp")
    public AuthDto.SendOtpResponse sendOtp(
            @Valid @RequestBody AuthDto.SendOtpRequest request
    ) {
        return authService.sendPhoneOtp(request);
    }

    // ============================================================
    // VERIFY PHONE OTP
    // ============================================================

    @PostMapping("/verify-otp")
    public AuthDto.AccessTokenResponse verifyOtp(
            @Valid @RequestBody AuthDto.VerifyOtpRequest request,
            @RequestHeader(
                    value = GUEST_HEADER,
                    required = false
            ) String guestSessionId,
            HttpServletResponse response
    ) {
        AuthDto.AccessTokenResponse result =
                authService.verifyPhoneOtp(request, response);

        cartService.mergeGuestCartIntoUserCart(
                result.userId(),
                guestSessionId
        );

        return result;
    }

    // ============================================================
    // GOOGLE SIGN-IN
    // ============================================================

    /**
     * Google Sign-In endpoint.
     *
     * Frontend must send the Google ID token in this format:
     *
     * {
     *     "idToken": "GOOGLE_ID_TOKEN"
     * }
     *
     * The ID token is verified server-side inside AuthService
     * through GoogleTokenVerifier.
     */
    @PostMapping("/google")
    public AuthDto.AccessTokenResponse google(
            @Valid @RequestBody AuthDto.GoogleLoginRequest request,
            @RequestHeader(
                    value = GUEST_HEADER,
                    required = false
            ) String guestSessionId,
            HttpServletResponse response
    ) {
        AuthDto.AccessTokenResponse result =
                authService.googleLogin(request, response);

        // Merge items that were added before Google login.
        cartService.mergeGuestCartIntoUserCart(
                result.userId(),
                guestSessionId
        );

        // If the Google-linked account is an ADMIN account,
        // record the successful admin login.
        auditAdminLoginIfApplicable(result);

        return result;
    }

    // ============================================================
    // AVAILABLE AUTH METHODS
    // ============================================================

    /**
     * Public endpoint used by the frontend to determine
     * which authentication methods are currently enabled.
     */
    @GetMapping("/methods")
    public AuthDto.AuthMethodsResponse methods() {
        return authSettingsService.publicMethods();
    }

    // ============================================================
    // REFRESH TOKEN
    // ============================================================

    @PostMapping("/refresh")
    public AuthDto.AccessTokenResponse refresh(
            HttpServletRequest request,
            HttpServletResponse response
    ) {
        return authService.refresh(request, response);
    }

    // ============================================================
    // LOGOUT
    // ============================================================

    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void logout(
            HttpServletRequest request,
            HttpServletResponse response
    ) {
        authService.logout(request, response);
    }

    // ============================================================
    // FORGOT PASSWORD
    // ============================================================

    @PostMapping("/forgot-password")
    public ResponseEntity<Void> forgotPassword(
            @Valid @RequestBody AuthDto.ForgotPasswordRequest request
    ) {
        authService.forgotPassword(request);
        return ResponseEntity.ok().build();
    }

    // ============================================================
    // RESET PASSWORD
    // ============================================================

    @PostMapping("/reset-password")
    public ResponseEntity<Void> resetPassword(
            @Valid @RequestBody AuthDto.ResetPasswordRequest request
    ) {
        authService.resetPassword(request);
        return ResponseEntity.ok().build();
    }

    // ============================================================
    // CHANGE PASSWORD
    // ============================================================

    @PostMapping("/change-password")
    public ResponseEntity<Void> changePassword(
            org.springframework.security.core.Authentication authentication,
            @Valid @RequestBody AuthDto.ChangePasswordRequest request
    ) {
        java.util.UUID userId =
                java.util.UUID.fromString(
                        (String) authentication.getPrincipal()
                );

        authService.changePassword(userId, request);

        return ResponseEntity.ok().build();
    }

    // ============================================================
    // ADMIN LOGIN AUDIT
    // ============================================================

    /**
     * Records successful authentication when the authenticated
     * account has ADMIN role.
     *
     * This is intentionally kept at controller level because
     * AuthService should not depend on AuditLogService.
     */
    private void auditAdminLoginIfApplicable(
            AuthDto.AccessTokenResponse result
    ) {
        if (!"ADMIN".equals(result.role())) {
            return;
        }

        auditLogService.log(
                result.userId(),
                AuditAction.ADMIN_LOGIN_SUCCEEDED,
                AuditTargetType.ADMIN_ACCOUNT,
                result.userId().toString(),
                null,
                null
        );
    }
}
