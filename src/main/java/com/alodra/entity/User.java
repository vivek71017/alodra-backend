package com.alodra.entity;

import com.alodra.enums.Role;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(
        name = "users",
        indexes = {
                @Index(name = "idx_users_email", columnList = "email", unique = true),
                @Index(name = "idx_users_phone", columnList = "phone", unique = true),
                @Index(name = "idx_users_google_subject", columnList = "google_subject_id", unique = true)
        }
)
@Getter
@Setter
@NoArgsConstructor
public class User {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    /* =========================================================
       EMAIL
    ========================================================= */

    @Column(unique = true, length = 254)
    private String email;

    /* =========================================================
       PASSWORD

       Null for Google-only accounts.
    ========================================================= */

    @Column(name = "password_hash", length = 100)
    private String passwordHash;

    /* =========================================================
       PHONE

       Nullable for email / Google accounts.
    ========================================================= */

    @Column(length = 20)
    private String phone;

    /* =========================================================
       PROFILE
    ========================================================= */

    @Column(name = "first_name", length = 100)
    private String firstName;

    @Column(name = "last_name", length = 100)
    private String lastName;

    /* =========================================================
       ROLE
    ========================================================= */

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Role role = Role.CUSTOMER;

    /* =========================================================
       ACCOUNT STATUS
    ========================================================= */

    @Column(nullable = false)
    private boolean enabled = true;

    @Column(name = "email_verified", nullable = false)
    private boolean emailVerified = false;

    /* =========================================================
       LOGIN SECURITY
    ========================================================= */

    @Column(name = "failed_login_attempts", nullable = false)
    private int failedLoginAttempts = 0;

    @Column(name = "locked_until")
    private Instant lockedUntil;

    /* =========================================================
       PASSWORD RESET
    ========================================================= */

    @Column(name = "reset_token_hash", length = 64)
    private String resetTokenHash;

    @Column(name = "reset_token_expires_at")
    private Instant resetTokenExpiresAt;

    /* =========================================================
       EMAIL OTP
    ========================================================= */

    @Column(name = "otp_hash", length = 64)
    private String otpHash;

    @Column(name = "otp_expires_at")
    private Instant otpExpiresAt;

    @Column(name = "otp_attempts", nullable = false)
    private int otpAttempts = 0;

    /* =========================================================
       GOOGLE AUTH

       Stores Google's stable "sub" identifier.

       Existing user:
       googleSubjectId != null

       Normal email account:
       googleSubjectId == null

       This allows one account to support both
       Email + Google login.
    ========================================================= */

    @Column(name = "google_subject_id", length = 255, unique = true)
    private String googleSubjectId;

    /* =========================================================
       TIMESTAMPS
    ========================================================= */

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @PrePersist
    void onCreate() {
        createdAt = Instant.now();
        updatedAt = createdAt;
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = Instant.now();
    }

    public boolean isLocked() {
        return lockedUntil != null
                && lockedUntil.isAfter(Instant.now());
    }
}