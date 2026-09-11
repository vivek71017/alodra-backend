package com.alodra.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;
import java.util.UUID;

import com.alodra.service.AuthService;
import com.alodra.entity.RefreshToken;

public interface RefreshTokenRepository extends JpaRepository<RefreshToken, UUID> {
    Optional<RefreshToken> findByTokenHash(String tokenHash);

    /**
     * Force-logout: revokes every still-valid refresh token for a customer in one bulk
     * UPDATE rather than fetching each row into memory and saving it back one at a
     * time. Uses the existing idx_refresh_tokens_user index (V3 migration) — no new
     * migration needed for this query to perform well.
     *
     * IMPORTANT — what this does NOT do: it does not (and, given this app's stateless
     * JWT access-token architecture, cannot) invalidate an access token that was
     * already issued before this call. That token remains valid until it naturally
     * expires (15 minutes, app.jwt.access-token-ttl-minutes). What this DOES guarantee:
     * the next time that access token expires and the client tries to use its refresh
     * cookie to get a new one, that refresh attempt will fail, because every row this
     * customer had is now revoked. See AuthService#forceLogout and
     * AdminCustomerDetailPage's copy for how this is described to the admin — never as
     * "instantly logged out everywhere."
     *
     * @return number of rows revoked, so the caller can report something meaningful
     *         ("no active sessions to revoke" vs "3 sessions revoked") rather than a
     *         generic success message regardless of whether anything happened.
     */
    @Modifying
    @Transactional
    @Query("update RefreshToken r set r.revoked = true where r.userId = :userId and r.revoked = false")
    int revokeAllForUser(@Param("userId") UUID userId);
}
