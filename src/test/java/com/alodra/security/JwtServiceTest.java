package com.alodra.security;

import io.jsonwebtoken.Claims;
import org.junit.jupiter.api.Test;

import java.util.Base64;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

import com.alodra.security.JwtAuthFilter;
import com.alodra.service.JwtService;

/**
 * Phase 13 security tests for the access-token contract JwtAuthFilter relies on.
 * JwtService.parse() is the single choke point every request's authentication goes
 * through — these tests exist to pin that it actually rejects every non-"valid,
 * unexpired, correctly signed" case, not just the happy path.
 */
class JwtServiceTest {

    private static final String SECRET = "a".repeat(64); // 256-bit+ test secret

    private JwtService service(long ttlMinutes) {
        return new JwtService(SECRET, ttlMinutes);
    }

    @Test
    void issuedTokenParsesBackToTheSameUserIdAndRole() {
        JwtService jwt = service(15);
        UUID userId = UUID.randomUUID();

        String token = jwt.issueAccessToken(userId, "ADMIN");
        Optional<Claims> claims = jwt.parse(token);

        assertThat(claims).isPresent();
        assertThat(claims.get().getSubject()).isEqualTo(userId.toString());
        assertThat(claims.get().get("role", String.class)).isEqualTo("ADMIN");
    }

    @Test
    void rejectsAnExpiredToken() {
        // Negative TTL: the token is already expired the instant it's issued.
        JwtService jwt = service(-1);
        String token = jwt.issueAccessToken(UUID.randomUUID(), "CUSTOMER");

        assertThat(jwt.parse(token)).isEmpty();
    }

    @Test
    void rejectsATokenWithATamperedSignature() {
        JwtService jwt = service(15);
        String token = jwt.issueAccessToken(UUID.randomUUID(), "CUSTOMER");
        String[] parts = token.split("\\.");
        // Flip the last character of the signature segment.
        char last = parts[2].charAt(parts[2].length() - 1);
        char replacement = last == 'A' ? 'B' : 'A';
        String tamperedSignature = parts[2].substring(0, parts[2].length() - 1) + replacement;
        String tampered = parts[0] + "." + parts[1] + "." + tamperedSignature;

        assertThat(jwt.parse(tampered)).isEmpty();
    }

    @Test
    void rejectsATokenWhosePayloadWasEditedToClaimAdminRole() {
        // The core privilege-escalation scenario: take a real CUSTOMER token, edit the
        // payload segment to say role=ADMIN, keep the original (now-mismatched)
        // signature. Signature verification must catch this — it's the entire reason
        // the role is embedded in a signed token rather than trusted from a header.
        JwtService jwt = service(15);
        String token = jwt.issueAccessToken(UUID.randomUUID(), "CUSTOMER");
        String[] parts = token.split("\\.");

        String payloadJson = new String(Base64.getUrlDecoder().decode(parts[1]));
        String forgedPayloadJson = payloadJson.replace("\"CUSTOMER\"", "\"ADMIN\"");
        String forgedPayload = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(forgedPayloadJson.getBytes());
        String forged = parts[0] + "." + forgedPayload + "." + parts[2];

        assertThat(jwt.parse(forged)).isEmpty();
    }

    @Test
    void rejectsATokenSignedWithADifferentSecret() {
        JwtService attackerJwt = new JwtService("b".repeat(64), 15);
        String tokenSignedByAttacker = attackerJwt.issueAccessToken(UUID.randomUUID(), "ADMIN");

        JwtService realService = service(15);

        assertThat(realService.parse(tokenSignedByAttacker)).isEmpty();
    }

    @Test
    void rejectsAMalformedNonJwtString() {
        JwtService jwt = service(15);

        assertThat(jwt.parse("not-a-jwt-at-all")).isEmpty();
        assertThat(jwt.parse("")).isEmpty();
    }

    @Test
    void rejectsAnUnsignedNoneAlgorithmToken() {
        // The classic "alg: none" bypass: header claims no signature is needed, and the
        // signature segment is empty. jjwt's verifyWith(key)-configured parser must
        // still refuse this rather than accepting an unsigned token as valid.
        String header = Base64.getUrlEncoder().withoutPadding()
                .encodeToString("{\"alg\":\"none\",\"typ\":\"JWT\"}".getBytes());
        String payload = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(("{\"sub\":\"" + UUID.randomUUID() + "\",\"role\":\"ADMIN\"}").getBytes());
        String noneAlgToken = header + "." + payload + ".";

        JwtService jwt = service(15);

        assertThat(jwt.parse(noneAlgToken)).isEmpty();
    }

    @Test
    void constructorRejectsAMissingOrBlankSecret() {
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                () -> new JwtService("", 15));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                () -> new JwtService(null, 15));
    }
}
