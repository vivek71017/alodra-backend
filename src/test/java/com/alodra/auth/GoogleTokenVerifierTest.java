package com.alodra.auth;

import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

import com.alodra.service.AuthService;
import com.alodra.service.EmailService;
import com.alodra.security.GoogleTokenVerifier;
import com.alodra.config.RazorpayConfig;

class GoogleTokenVerifierTest {

    /**
     * The one behavior of this class that's meaningfully testable without either a real
     * network call to Google's certs endpoint or a real Google-signed token (neither of
     * which is available in this environment — see the Phase 8 report's "Tests actually
     * executed" section): when GOOGLE_CLIENT_ID isn't configured, verify() must return
     * empty rather than NPE or throw, so AuthService.googleLogin's "Invalid Google
     * sign-in" rejection path is reachable in an environment where Google Sign-In simply
     * hasn't been configured yet (mirrors RazorpayConfig/EmailService's "not configured
     * -> clear rejection, not a crash" pattern elsewhere in this codebase).
     */
    @Test
    void verifyReturnsEmptyWhenClientIdIsNotConfigured() {
        GoogleTokenVerifier verifier = new GoogleTokenVerifier("");
        Optional<GoogleTokenVerifier.GoogleIdentity> result = verifier.verify("any-token-value");
        assertThat(result).isEmpty();
    }

    @Test
    void verifyReturnsEmptyForABlankToken() {
        GoogleTokenVerifier verifier = new GoogleTokenVerifier("some-client-id.apps.googleusercontent.com");
        assertThat(verifier.verify(null)).isEmpty();
        assertThat(verifier.verify("")).isEmpty();
        assertThat(verifier.verify("   ")).isEmpty();
    }
}
