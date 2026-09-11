package com.alodra.auth;

import com.alodra.service.JwtService;
import com.alodra.enums.Role;
import com.alodra.entity.User;
import com.alodra.repository.UserRepository;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.alodra.dto.AuthDto;
import com.alodra.service.AuthService;
import com.alodra.service.AuthSettingsService;
import com.alodra.service.EmailService;
import com.alodra.security.GoogleTokenVerifier;
import com.alodra.service.PhoneOtpService;
import com.alodra.repository.RefreshTokenRepository;

@ExtendWith(MockitoExtension.class)
class AuthServiceTest {

    @Mock private UserRepository userRepository;
    @Mock private RefreshTokenRepository refreshTokenRepository;
    @Mock private JwtService jwtService;
    @Mock private EmailService emailService;
    @Mock private PhoneOtpService phoneOtpService;
    @Mock private AuthSettingsService authSettingsService;
    @Mock private GoogleTokenVerifier googleTokenVerifier;
    @Mock private HttpServletResponse response;

    private final PasswordEncoder passwordEncoder = new BCryptPasswordEncoder();
    private AuthService authService;

    private User existingUser;

    @BeforeEach
    void setUp() {
        authService = new AuthService(userRepository, refreshTokenRepository, passwordEncoder, jwtService,
                emailService, phoneOtpService, authSettingsService, googleTokenVerifier);
        ReflectionTestUtils.setField(authService, "refreshTtlDays", 7L);
        ReflectionTestUtils.setField(authService, "secureCookies", false);

        // Every method defaults to enabled, matching AuthSettingsService's real
        // backward-compatible defaults — individual Phase 8 tests below override one
        // flag at a time to false. lenient() because not every existing (pre-Phase-8)
        // test below exercises every gated method, so not every stub here is used by
        // every test.
        Mockito.lenient().when(authSettingsService.isGoogleEnabled()).thenReturn(true);
        Mockito.lenient().when(authSettingsService.isEmailPasswordEnabled()).thenReturn(true);
        Mockito.lenient().when(authSettingsService.isEmailOtpEnabled()).thenReturn(true);
        Mockito.lenient().when(authSettingsService.isPhoneOtpEnabled()).thenReturn(true);

        existingUser = new User();
        existingUser.setId(UUID.randomUUID());
        existingUser.setEmail("customer@alodra.test");
        existingUser.setPasswordHash(passwordEncoder.encode("correct-horse-battery"));
        existingUser.setRole(Role.CUSTOMER);
        existingUser.setEnabled(true);
        existingUser.setEmailVerified(true);
    }

    @Test
    void loginWithWrongPasswordFiveTimesLocksTheAccount() {
        when(userRepository.findByEmail("customer@alodra.test")).thenReturn(Optional.of(existingUser));
        when(userRepository.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));

        var badLogin = new AuthDto.LoginRequest("customer@alodra.test", "wrong-password");

        for (int i = 0; i < 4; i++) {
            assertThatThrownBy(() -> authService.login(badLogin, response))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("Invalid email or password");
        }
        assertThat(existingUser.isLocked()).isFalse(); // 4 failures: not locked yet

        assertThatThrownBy(() -> authService.login(badLogin, response))
                .isInstanceOf(IllegalArgumentException.class); // 5th failure trips the lock
        assertThat(existingUser.isLocked()).isTrue();

        // Even the correct password is now rejected while locked.
        var goodLogin = new AuthDto.LoginRequest("customer@alodra.test", "correct-horse-battery");
        assertThatThrownBy(() -> authService.login(goodLogin, response))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("locked");
    }

    @Test
    void successfulLoginResetsFailedAttempts() {
        existingUser.setFailedLoginAttempts(3);
        when(userRepository.findByEmail("customer@alodra.test")).thenReturn(Optional.of(existingUser));
        when(userRepository.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));
        when(jwtService.issueAccessToken(any(), any())).thenReturn("fake-jwt");

        var goodLogin = new AuthDto.LoginRequest("customer@alodra.test", "correct-horse-battery");
        AuthDto.AccessTokenResponse result = authService.login(goodLogin, response);

        assertThat(result.accessToken()).isEqualTo("fake-jwt");
        assertThat(existingUser.getFailedLoginAttempts()).isZero();
    }

    @Test
    void loginRejectsUnverifiedAccountEvenWithCorrectPassword() {
        existingUser.setEmailVerified(false);
        when(userRepository.findByEmail("customer@alodra.test")).thenReturn(Optional.of(existingUser));

        var goodLogin = new AuthDto.LoginRequest("customer@alodra.test", "correct-horse-battery");
        assertThatThrownBy(() -> authService.login(goodLogin, response))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("verify your email");
    }

    @Test
    void registerCreatesAnUnverifiedUserAndSendsAnOtp() {
        when(userRepository.existsByEmail("new@alodra.test")).thenReturn(false);
        when(userRepository.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));

        AuthDto.RegisterResponse result = authService.register(new AuthDto.RegisterRequest("new@alodra.test", "a-long-enough-password"));

        assertThat(result.message()).contains("verification code");
        verify(emailService).sendOtpEmail(org.mockito.ArgumentMatchers.eq("new@alodra.test"), any());
    }

    @Test
    void verifyEmailWithWrongOtpDoesNotActivateTheAccount() {
        existingUser.setEmailVerified(false);
        existingUser.setOtpHash("not-a-real-hash");
        existingUser.setOtpExpiresAt(java.time.Instant.now().plusSeconds(600));
        when(userRepository.findByEmail("customer@alodra.test")).thenReturn(Optional.of(existingUser));
        when(userRepository.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));

        var req = new AuthDto.VerifyEmailRequest("customer@alodra.test", "000000");
        assertThatThrownBy(() -> authService.verifyEmail(req, response))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(existingUser.isEmailVerified()).isFalse();
        assertThat(existingUser.getOtpAttempts()).isEqualTo(1);
    }

    // ---------- Phone + OTP ----------

    @Test
    void verifyPhoneOtpForUnknownPhoneCreatesANewCustomerAccount() {
        when(phoneOtpService.verifyOtp("+919876543210", "482913")).thenReturn(PhoneOtpService.VerifyResult.SUCCESS);
        when(userRepository.findByPhone("+919876543210")).thenReturn(Optional.empty());
        when(userRepository.save(any(User.class))).thenAnswer(inv -> {
            User u = inv.getArgument(0);
            u.setId(UUID.randomUUID());
            return u;
        });
        when(jwtService.issueAccessToken(any(), any())).thenReturn("fake-jwt");

        var req = new AuthDto.VerifyOtpRequest("9876543210", "482913");
        AuthDto.AccessTokenResponse result = authService.verifyPhoneOtp(req, response);

        assertThat(result.accessToken()).isEqualTo("fake-jwt");
        assertThat(result.role()).isEqualTo("CUSTOMER");

        var userCaptor = org.mockito.ArgumentCaptor.forClass(User.class);
        verify(userRepository).save(userCaptor.capture());
        User created = userCaptor.getValue();
        assertThat(created.getPhone()).isEqualTo("+919876543210");
        assertThat(created.getRole()).isEqualTo(Role.CUSTOMER); // never ADMIN, never client-controlled
        assertThat(created.getPasswordHash()).isNull();
        assertThat(created.getEmail()).isNull();
    }

    @Test
    void verifyPhoneOtpForExistingPhoneLogsInWithoutCreatingADuplicate() {
        User phoneUser = new User();
        phoneUser.setId(UUID.randomUUID());
        phoneUser.setPhone("+919876543210");
        phoneUser.setRole(Role.CUSTOMER);
        phoneUser.setEnabled(true);

        when(phoneOtpService.verifyOtp("+919876543210", "111222")).thenReturn(PhoneOtpService.VerifyResult.SUCCESS);
        when(userRepository.findByPhone("+919876543210")).thenReturn(Optional.of(phoneUser));
        when(jwtService.issueAccessToken(any(), any())).thenReturn("fake-jwt");

        var req = new AuthDto.VerifyOtpRequest("+919876543210", "111222");
        authService.verifyPhoneOtp(req, response);

        verify(userRepository, org.mockito.Mockito.never()).save(any(User.class));
    }

    @Test
    void verifyPhoneOtpRejectsInvalidCode() {
        when(phoneOtpService.verifyOtp("+919876543210", "000000"))
                .thenReturn(PhoneOtpService.VerifyResult.INVALID_OR_EXPIRED);

        var req = new AuthDto.VerifyOtpRequest("9876543210", "000000");
        assertThatThrownBy(() -> authService.verifyPhoneOtp(req, response))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Invalid or expired");
    }

    @Test
    void verifyPhoneOtpRejectsTooManyAttemptsTheSameAsInvalid() {
        when(phoneOtpService.verifyOtp("+919876543210", "999999"))
                .thenReturn(PhoneOtpService.VerifyResult.TOO_MANY_ATTEMPTS);

        var req = new AuthDto.VerifyOtpRequest("9876543210", "999999");
        // Same generic error as an invalid code — doesn't leak attempt-counting internals.
        assertThatThrownBy(() -> authService.verifyPhoneOtp(req, response))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Invalid or expired");
    }

    @Test
    void verifyPhoneOtpRejectsDisabledAccount() {
        User disabledUser = new User();
        disabledUser.setId(UUID.randomUUID());
        disabledUser.setPhone("+919876543210");
        disabledUser.setRole(Role.CUSTOMER);
        disabledUser.setEnabled(false);

        when(phoneOtpService.verifyOtp("+919876543210", "123456")).thenReturn(PhoneOtpService.VerifyResult.SUCCESS);
        when(userRepository.findByPhone("+919876543210")).thenReturn(Optional.of(disabledUser));

        var req = new AuthDto.VerifyOtpRequest("9876543210", "123456");
        assertThatThrownBy(() -> authService.verifyPhoneOtp(req, response))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("disabled");
    }

    @Test
    void sendPhoneOtpRejectsMalformedPhoneWithoutCallingPhoneOtpService() {
        var req = new AuthDto.SendOtpRequest("not-a-phone-number-at-all");
        assertThatThrownBy(() -> authService.sendPhoneOtp(req))
                .isInstanceOf(IllegalArgumentException.class);
        verify(phoneOtpService, org.mockito.Mockito.never()).sendOtp(any());
    }

    @Test
    void sendPhoneOtpSurfacesRedisUnavailableAsAControlledServerError() {
        org.mockito.Mockito.doThrow(new PhoneOtpService.RedisUnavailableException(new RuntimeException("down")))
                .when(phoneOtpService).sendOtp(any());
        var req = new AuthDto.SendOtpRequest("9876543210");
        assertThatThrownBy(() -> authService.sendPhoneOtp(req))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void loginRejectsAPhoneOnlyAccountAttemptingPasswordLoginWithGenericError() {
        User phoneOnly = new User();
        phoneOnly.setId(UUID.randomUUID());
        phoneOnly.setEmail("hybrid@alodra.test"); // has email but no password (edge case)
        phoneOnly.setPhone("+919876543210");
        phoneOnly.setPasswordHash(null);
        phoneOnly.setRole(Role.CUSTOMER);
        phoneOnly.setEnabled(true);

        when(userRepository.findByEmail("hybrid@alodra.test")).thenReturn(Optional.of(phoneOnly));
        when(userRepository.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));

        var req = new AuthDto.LoginRequest("hybrid@alodra.test", "any-password");
        assertThatThrownBy(() -> authService.login(req, response))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Invalid email or password"); // same generic message as a wrong password
    }

    @Test
    void changePasswordRejectsPhoneOnlyAccountWithAClearMessage() {
        User phoneOnly = new User();
        phoneOnly.setId(UUID.randomUUID());
        phoneOnly.setPhone("+919876543210");
        phoneOnly.setPasswordHash(null);
        phoneOnly.setRole(Role.CUSTOMER);

        when(userRepository.findById(phoneOnly.getId())).thenReturn(Optional.of(phoneOnly));

        var req = new AuthDto.ChangePasswordRequest("whatever", "a-new-long-password");
        assertThatThrownBy(() -> authService.changePassword(phoneOnly.getId(), req))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("phone number");
    }

    // ---------- Phase 8: authentication-method enforcement ----------

    @Test
    void loginRejectedWhenEmailPasswordDisabled() {
        when(authSettingsService.isEmailPasswordEnabled()).thenReturn(false);
        var req = new AuthDto.LoginRequest("customer@alodra.test", "correct-horse-battery");
        assertThatThrownBy(() -> authService.login(req, response))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("disabled");
        verify(userRepository, Mockito.never()).findByEmail(any());
    }

    @Test
    void registerRejectedWhenEmailPasswordDisabled() {
        when(authSettingsService.isEmailPasswordEnabled()).thenReturn(false);
        var req = new AuthDto.RegisterRequest("new@alodra.test", "a-long-enough-password");
        assertThatThrownBy(() -> authService.register(req))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("disabled");
        verify(userRepository, Mockito.never()).existsByEmail(any());
    }

    @Test
    void verifyEmailRejectedWhenEmailOtpDisabled() {
        when(authSettingsService.isEmailOtpEnabled()).thenReturn(false);
        var req = new AuthDto.VerifyEmailRequest("customer@alodra.test", "123456");
        assertThatThrownBy(() -> authService.verifyEmail(req, response))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("disabled");
        verify(userRepository, Mockito.never()).findByEmail(any());
    }

    @Test
    void resendOtpSilentlyNoOpsWhenEmailOtpDisabled() {
        when(authSettingsService.isEmailOtpEnabled()).thenReturn(false);
        // Deliberately does NOT throw — see resendOtp's javadoc for why (no-enumeration
        // guarantee: this endpoint must not behave differently for a disabled method
        // than it does for "email not found").
        authService.resendOtp(new AuthDto.ResendOtpRequest("customer@alodra.test"));
        verify(userRepository, Mockito.never()).findByEmail(any());
    }

    @Test
    void sendPhoneOtpRejectedWhenPhoneOtpDisabled() {
        when(authSettingsService.isPhoneOtpEnabled()).thenReturn(false);
        var req = new AuthDto.SendOtpRequest("9876543210");
        assertThatThrownBy(() -> authService.sendPhoneOtp(req))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("disabled");
        verify(phoneOtpService, Mockito.never()).sendOtp(any());
    }

    @Test
    void verifyPhoneOtpRejectedWhenPhoneOtpDisabled() {
        when(authSettingsService.isPhoneOtpEnabled()).thenReturn(false);
        var req = new AuthDto.VerifyOtpRequest("9876543210", "123456");
        assertThatThrownBy(() -> authService.verifyPhoneOtp(req, response))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("disabled");
        verify(phoneOtpService, Mockito.never()).verifyOtp(any(), any());
    }

    @Test
    void googleLoginRejectedWhenGoogleDisabled() {
        when(authSettingsService.isGoogleEnabled()).thenReturn(false);
        var req = new AuthDto.GoogleLoginRequest("some-id-token");
        assertThatThrownBy(() -> authService.googleLogin(req, response))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("disabled");
        verify(googleTokenVerifier, Mockito.never()).verify(any());
    }

    // ---------- Phase 8: Google Sign-In ----------

    @Test
    void googleLoginRejectsAnInvalidToken() {
        when(googleTokenVerifier.verify("bad-token")).thenReturn(Optional.empty());
        var req = new AuthDto.GoogleLoginRequest("bad-token");
        assertThatThrownBy(() -> authService.googleLogin(req, response))
                .isInstanceOf(IllegalArgumentException.class);
        verify(userRepository, Mockito.never()).save(any());
    }

    @Test
    void googleLoginRejectsAnUnverifiedGoogleEmail() {
        when(googleTokenVerifier.verify("token")).thenReturn(
                Optional.of(new GoogleTokenVerifier.GoogleIdentity("google-sub-1", "someone@gmail.com", false)));
        var req = new AuthDto.GoogleLoginRequest("token");
        assertThatThrownBy(() -> authService.googleLogin(req, response))
                .isInstanceOf(IllegalArgumentException.class);
        verify(userRepository, Mockito.never()).save(any());
    }

    @Test
    void googleLoginCreatesANewVerifiedCustomerForAFirstTimeGoogleUser() {
        when(googleTokenVerifier.verify("token")).thenReturn(
                Optional.of(new GoogleTokenVerifier.GoogleIdentity("google-sub-1", "newperson@gmail.com", true)));
        when(userRepository.findByGoogleSubjectId("google-sub-1")).thenReturn(Optional.empty());
        when(userRepository.findByEmail("newperson@gmail.com")).thenReturn(Optional.empty());
        when(userRepository.save(any(User.class))).thenAnswer(inv -> {
            User u = inv.getArgument(0);
            u.setId(UUID.randomUUID());
            return u;
        });
        when(jwtService.issueAccessToken(any(), any())).thenReturn("fake-jwt");

        AuthDto.AccessTokenResponse result = authService.googleLogin(new AuthDto.GoogleLoginRequest("token"), response);

        assertThat(result.accessToken()).isEqualTo("fake-jwt");
        var captor = org.mockito.ArgumentCaptor.forClass(User.class);
        verify(userRepository).save(captor.capture());
        User created = captor.getValue();
        assertThat(created.getEmail()).isEqualTo("newperson@gmail.com");
        assertThat(created.isEmailVerified()).isTrue(); // Google already verified it — no second OTP
        assertThat(created.getPasswordHash()).isNull();
        assertThat(created.getGoogleSubjectId()).isEqualTo("google-sub-1");
        assertThat(created.getRole()).isEqualTo(Role.CUSTOMER);
    }

    @Test
    void googleLoginReusesAnAlreadyLinkedAccountByGoogleSubjectId() {
        User linked = new User();
        linked.setId(UUID.randomUUID());
        linked.setEmail("returning@gmail.com");
        linked.setGoogleSubjectId("google-sub-2");
        linked.setRole(Role.CUSTOMER);
        linked.setEnabled(true);
        linked.setEmailVerified(true);

        when(googleTokenVerifier.verify("token")).thenReturn(
                Optional.of(new GoogleTokenVerifier.GoogleIdentity("google-sub-2", "returning@gmail.com", true)));
        when(userRepository.findByGoogleSubjectId("google-sub-2")).thenReturn(Optional.of(linked));
        when(jwtService.issueAccessToken(any(), any())).thenReturn("fake-jwt");

        authService.googleLogin(new AuthDto.GoogleLoginRequest("token"), response);

        // Already-linked path never touches findByEmail or save — no re-linking work needed.
        verify(userRepository, Mockito.never()).findByEmail(any());
        verify(userRepository, Mockito.never()).save(any());
    }

    @Test
    void googleLoginLinksToAnExistingVerifiedEmailPasswordAccountWithoutDuplicating() {
        User existing = new User();
        existing.setId(UUID.randomUUID());
        existing.setEmail("both@alodra.test");
        existing.setPasswordHash(passwordEncoder.encode("their-existing-password"));
        existing.setRole(Role.CUSTOMER);
        existing.setEnabled(true);
        existing.setEmailVerified(true); // already proven via this app's own OTP flow

        when(googleTokenVerifier.verify("token")).thenReturn(
                Optional.of(new GoogleTokenVerifier.GoogleIdentity("google-sub-3", "both@alodra.test", true)));
        when(userRepository.findByGoogleSubjectId("google-sub-3")).thenReturn(Optional.empty());
        when(userRepository.findByEmail("both@alodra.test")).thenReturn(Optional.of(existing));
        when(userRepository.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));
        when(jwtService.issueAccessToken(any(), any())).thenReturn("fake-jwt");

        authService.googleLogin(new AuthDto.GoogleLoginRequest("token"), response);

        // Linked onto the SAME row — no new user created, existing password preserved.
        verify(userRepository, Mockito.times(1)).save(any(User.class));
        assertThat(existing.getGoogleSubjectId()).isEqualTo("google-sub-3");
        assertThat(existing.getPasswordHash()).isNotNull(); // untouched — was already verified
    }

    @Test
    void googleLoginClaimingAnUnverifiedExistingRowClearsItsStaleCredentials() {
        User abandoned = new User();
        abandoned.setId(UUID.randomUUID());
        abandoned.setEmail("squatted@alodra.test");
        abandoned.setPasswordHash(passwordEncoder.encode("whoever-registered-this-first"));
        abandoned.setRole(Role.CUSTOMER);
        abandoned.setEnabled(true);
        abandoned.setEmailVerified(false); // never completed our OTP flow

        when(googleTokenVerifier.verify("token")).thenReturn(
                Optional.of(new GoogleTokenVerifier.GoogleIdentity("google-sub-4", "squatted@alodra.test", true)));
        when(userRepository.findByGoogleSubjectId("google-sub-4")).thenReturn(Optional.empty());
        when(userRepository.findByEmail("squatted@alodra.test")).thenReturn(Optional.of(abandoned));
        when(userRepository.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));
        when(jwtService.issueAccessToken(any(), any())).thenReturn("fake-jwt");

        authService.googleLogin(new AuthDto.GoogleLoginRequest("token"), response);

        assertThat(abandoned.isEmailVerified()).isTrue();
        assertThat(abandoned.getGoogleSubjectId()).isEqualTo("google-sub-4");
        // The stale password set by whoever originally registered this row must NOT
        // still work afterward — see googleLogin's javadoc for the full reasoning.
        assertThat(abandoned.getPasswordHash()).isNull();
    }

    @Test
    void googleLoginRejectsADisabledAccountEvenIfAlreadyLinked() {
        User disabled = new User();
        disabled.setId(UUID.randomUUID());
        disabled.setEmail("blocked@gmail.com");
        disabled.setGoogleSubjectId("google-sub-5");
        disabled.setRole(Role.CUSTOMER);
        disabled.setEnabled(false);
        disabled.setEmailVerified(true);

        when(googleTokenVerifier.verify("token")).thenReturn(
                Optional.of(new GoogleTokenVerifier.GoogleIdentity("google-sub-5", "blocked@gmail.com", true)));
        when(userRepository.findByGoogleSubjectId("google-sub-5")).thenReturn(Optional.of(disabled));

        assertThatThrownBy(() -> authService.googleLogin(new AuthDto.GoogleLoginRequest("token"), response))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("disabled");
    }
}
