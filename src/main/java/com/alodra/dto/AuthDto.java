package com.alodra.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.util.UUID;

public class AuthDto {

    /* =========================================================
       EMAIL REGISTER
    ========================================================= */

    public record RegisterRequest(

            @NotBlank
            @Size(
                    min = 2,
                    max = 100,
                    message = "First name must be between 2 and 100 characters"
            )
            String firstName,

            @NotBlank
            @Size(
                    min = 2,
                    max = 100,
                    message = "Last name must be between 2 and 100 characters"
            )
            String lastName,

            @NotBlank
            @Email
            @Size(max = 254)
            String email,

            @NotBlank
            @Size(
                    min = 10,
                    max = 72,
                    message = "Password must be at least 10 characters"
            )
            String password
    ) {}

    public record RegisterResponse(
            String message
    ) {}

    /* =========================================================
       EMAIL VERIFICATION
    ========================================================= */

    public record VerifyEmailRequest(

            @NotBlank
            @Email
            String email,

            @NotBlank
            @Size(min = 6, max = 6)
            String otp
    ) {}

    public record ResendOtpRequest(

            @NotBlank
            @Email
            String email
    ) {}

    /* =========================================================
       EMAIL LOGIN
    ========================================================= */

    public record LoginRequest(

            @NotBlank
            @Email
            String email,

            @NotBlank
            String password
    ) {}

    /* =========================================================
       FORGOT PASSWORD
    ========================================================= */

    public record ForgotPasswordRequest(

            @NotBlank
            @Email
            String email
    ) {}

    public record ResetPasswordRequest(

            @NotBlank
            String token,

            @NotBlank
            @Size(min = 10, max = 72)
            String newPassword
    ) {}

    public record ChangePasswordRequest(

            @NotBlank
            String currentPassword,

            @NotBlank
            @Size(min = 10, max = 72)
            String newPassword
    ) {}

    /* =========================================================
       PHONE OTP
    ========================================================= */

    public record SendOtpRequest(

            @NotBlank
            @Size(max = 20)
            String phone
    ) {}

    public record SendOtpResponse(
            String message
    ) {}

    public record VerifyOtpRequest(

            @NotBlank
            @Size(max = 20)
            String phone,

            @NotBlank
            @Size(min = 6, max = 6)
            String otp
    ) {}

    /* =========================================================
       GOOGLE LOGIN / SIGNUP

       Same endpoint handles:

       1. Existing Google account → Login
       2. New Google account → Create account automatically
    ========================================================= */

    public record GoogleLoginRequest(

            @NotBlank
            String idToken
    ) {}

    /* =========================================================
       AUTH RESPONSE
    ========================================================= */

    public record AccessTokenResponse(
            String accessToken,
            long expiresInSeconds,
            String role,
            UUID userId
    ) {}

    /* =========================================================
       AUTH METHODS

       Controlled by Admin Panel
    ========================================================= */

    public record AuthMethodsResponse(
            boolean google,
            boolean emailPassword,
            boolean emailOtp,
            boolean phoneOtp
    ) {}
}