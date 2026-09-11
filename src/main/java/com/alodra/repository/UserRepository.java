package com.alodra.repository;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import com.alodra.service.AuthService;
import com.alodra.enums.Role;
import com.alodra.entity.User;

public interface UserRepository extends JpaRepository<User, UUID> {
    Optional<User> findByEmail(String email);
    boolean existsByEmail(String email);
    Optional<User> findByPhone(String phone);
    boolean existsByPhone(String phone);
    Optional<User> findByResetTokenHash(String resetTokenHash);
    /** Phase 8: primary lookup for an already-linked Google account — see AuthService's
     *  Google login method. Looked up by Google's stable "sub" claim, not by email. */
    Optional<User> findByGoogleSubjectId(String googleSubjectId);
    Page<User> findByRole(Role role, Pageable pageable);

    /**
     * Admin customer search/filter. "q" matches email OR phone (case-insensitive
     * substring) OR the id itself (exact match on the string form — a partial-UUID
     * substring match isn't attempted, since :q is cast to text via CONCAT rather than
     * genuinely comparing against id, keeping this a single simple query instead of a
     * dynamic-criteria builder for one more edge case). No "name" filter — the User
     * entity has no name field, and the phone-auth work never introduced one.
     * No "phone verified" filter — phone is only ever set after a successful OTP
     * verification (see AuthService#verifyPhoneOtp), so a non-null phone already IS a
     * verified phone; there is no unverified-phone state to filter on separately.
     */
    @Query("""
           select u from User u
           where u.role = 'CUSTOMER'
             and (:q is null
                  or lower(u.email) like lower(concat('%', :q, '%'))
                  or u.phone like concat('%', :q, '%')
                  or cast(u.id as string) = :q)
             and (:enabled is null or u.enabled = :enabled)
             and (:emailVerified is null or u.emailVerified = :emailVerified)
           order by u.createdAt desc
           """)
    Page<User> search(
            @Param("q") String query,
            @Param("enabled") Boolean enabled,
            @Param("emailVerified") Boolean emailVerified,
            Pageable pageable
    );

    // --- Phase 6: dashboard/analytics reads. Explicitly role-scoped to CUSTOMER
    // wherever the dashboard's "customers" metrics are involved, per the instruction
    // not to count ADMIN accounts as customers — the same rule search() above already
    // applies to the customer list/search feature.

    /** All-time customer count — not date-range-scoped; "Total customers" reads as a
     *  cumulative total regardless of the dashboard's selected analytics window. */
    long countByRole(Role role);

    /** New customers within the selected date range, by account creation time. */
    long countByRoleAndCreatedAtBetween(Role role, Instant from, Instant to);

    /** Enabled vs disabled breakdown among customers — all-time, same reasoning as
     *  countByRole above. */
    long countByRoleAndEnabled(Role role, boolean enabled);
}
