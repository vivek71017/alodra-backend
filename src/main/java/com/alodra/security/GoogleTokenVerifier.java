package com.alodra.security;

import com.google.api.client.googleapis.auth.oauth2.GoogleIdToken;
import com.google.api.client.googleapis.auth.oauth2.GoogleIdTokenVerifier;
import com.google.api.client.http.javanet.NetHttpTransport;
import com.google.api.client.json.gson.GsonFactory;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.Collections;
import java.util.Optional;

@Component
@Slf4j
public class GoogleTokenVerifier {

    private final GoogleIdTokenVerifier verifier;

    public GoogleTokenVerifier(
            @Value("${app.google.client-id:}") String googleClientId
    ) {
        if (googleClientId == null || googleClientId.isBlank()) {
            this.verifier = null;
            log.info("GOOGLE_CLIENT_ID is not configured — Google sign-in is disabled until configured.");
            return;
        }

        this.verifier = new GoogleIdTokenVerifier.Builder(
                new NetHttpTransport(),
                GsonFactory.getDefaultInstance()
        )
                .setAudience(
                        Collections.singletonList(googleClientId)
                )
                .build();
    }

    public Optional<GoogleIdentity> verify(String idToken) {

        if (verifier == null) {
            log.warn("Google sign-in rejected: Google authentication is not configured");
            return Optional.empty();
        }

        if (idToken == null || idToken.isBlank()) {
            log.warn("Google sign-in rejected: empty ID token");
            return Optional.empty();
        }

        try {
            GoogleIdToken googleIdToken = verifier.verify(idToken);

            if (googleIdToken == null) {
                log.warn("Google sign-in rejected: token verification returned null");
                return Optional.empty();
            }

            GoogleIdToken.Payload payload = googleIdToken.getPayload();

            String subject = payload.getSubject();
            String email = payload.getEmail();
            Boolean emailVerified = payload.getEmailVerified();

            String firstName = (String) payload.get("given_name");
            String lastName = (String) payload.get("family_name");

            if (subject == null || subject.isBlank()) {
                log.warn("Google sign-in rejected: missing subject");
                return Optional.empty();
            }

            if (email == null || email.isBlank()) {
                log.warn("Google sign-in rejected: missing email");
                return Optional.empty();
            }

            if (!Boolean.TRUE.equals(emailVerified)) {
                log.warn(
                        "Google sign-in rejected: email is not verified for {}",
                        email
                );
                return Optional.empty();
            }

            return Optional.of(
                    new GoogleIdentity(
                            subject,
                            email,
                            true,
                            firstName,
                            lastName
                    )
            );

        } catch (Exception e) {
            log.warn(
                    "Google sign-in rejected: token verification failed: {}",
                    e.getMessage()
            );
            return Optional.empty();
        }
    }

    public record GoogleIdentity(
            String subject,
            String email,
            boolean emailVerified,
            String firstName,
            String lastName
    ) {}
}
