package com.alodra.dto;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import com.alodra.entity.User;
import com.alodra.repository.UserRepository;

public class UserDto {

    public record CustomerResponse(
            UUID id,
            String email,
            String phone,
            boolean enabled,
            boolean emailVerified,
            Instant createdAt
    ) {
        public static CustomerResponse from(User u) {
            return new CustomerResponse(
                    u.getId(),
                    u.getEmail(),
                    u.getPhone(),
                    u.isEnabled(),
                    u.isEmailVerified(),
                    u.getCreatedAt()
            );
        }
    }

    public record ProfileResponse(
            UUID id,
            String firstName,
            String lastName,
            String email,
            String phone,
            String role,
            boolean enabled,
            boolean emailVerified,
            boolean googleLinked,
            Instant createdAt
    ) {
        public static ProfileResponse from(User u) {
            return new ProfileResponse(
                    u.getId(),
                    u.getFirstName(),
                    u.getLastName(),
                    u.getEmail(),
                    u.getPhone(),
                    u.getRole().name(),
                    u.isEnabled(),
                    u.isEmailVerified(),
                    u.getGoogleSubjectId() != null,
                    u.getCreatedAt()
            );
        }
    }

    public record UpdateProfileRequest(
            @NotBlank(message = "First name is required")
            @Size(
                    min = 2,
                    max = 50,
                    message = "First name must be between 2 and 50 characters"
            )
            String firstName,

            @NotBlank(message = "Last name is required")
            @Size(
                    min = 2,
                    max = 50,
                    message = "Last name must be between 2 and 50 characters"
            )
            String lastName,

            @NotBlank(message = "Phone number is required")
            @Pattern(
                    regexp = "^[0-9]{10}$",
                    message = "Phone number must be exactly 10 digits"
            )
            String phone
    ) {}

    /**
     * Everything the admin customer-detail page needs, aggregated from existing,
     * already-safe DTOs — never a raw entity anywhere in this shape. "Last login" is
     * deliberately absent: this application does not record login timestamps anywhere
     * (confirmed by inspecting User — no such column exists), so rather than fabricate
     * a value, the field simply isn't offered. Same reasoning for "phone verified" (see
     * UserRepository#search's javadoc) — it isn't a distinct state this system tracks,
     * so it isn't presented as one.
     */
    public record CustomerDetailResponse(
            CustomerResponse overview,
            List<com.alodra.dto.OrderDto.Response> orders,
            List<com.alodra.dto.AddressDto.Response> addresses,
            com.alodra.dto.WishlistDto.Response wishlist,
            List<com.alodra.dto.ReviewDto.Response> reviews,
            ActivitySummary activity
    ) {}

    /**
     * Safe, already-non-secret account-state signals — none of this is a credential.
     * failedLoginAttempts/currentlyLocked/lockedUntil are operational/security triage
     * information (useful for a support admin to see "this account has been locked out
     * a few times recently"), not authentication secrets themselves.
     */
    public record ActivitySummary(
            Instant registeredAt,
            boolean emailVerified,
            boolean accountEnabled,
            int failedLoginAttempts,
            boolean currentlyLocked,
            Instant lockedUntil
    ) {
        public static ActivitySummary from(User u) {
            return new ActivitySummary(
                    u.getCreatedAt(),
                    u.isEmailVerified(),
                    u.isEnabled(),
                    u.getFailedLoginAttempts(),
                    u.isLocked(),
                    u.getLockedUntil()
            );
        }
    }
}
