package com.alodra.user;

import com.alodra.repository.AddressRepository;
import com.alodra.enums.AuditAction;
import com.alodra.service.AuditLogService;
import com.alodra.enums.AuditTargetType;
import com.alodra.service.AuthService;
import com.alodra.exception.ResourceNotFoundException;
import com.alodra.repository.OrderRepository;
import com.alodra.repository.ReviewRepository;
import com.alodra.service.WishlistService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.alodra.enums.Role;
import com.alodra.entity.User;
import com.alodra.service.UserAdminService;
import com.alodra.repository.UserRepository;

@ExtendWith(MockitoExtension.class)
class UserAdminServiceTest {

    @Mock private UserRepository userRepository;
    @Mock private OrderRepository orderRepository;
    @Mock private AddressRepository addressRepository;
    @Mock private ReviewRepository reviewRepository;
    @Mock private WishlistService wishlistService;
    @Mock private AuthService authService;
    @Mock private AuditLogService auditLogService;

    @InjectMocks
    private UserAdminService userAdminService;

    private final UUID adminId = UUID.randomUUID();
    private final UUID customerId = UUID.randomUUID();

    private User customer(boolean enabled) {
        User user = new User();
        user.setId(customerId);
        user.setEmail("customer@alodra.test");
        user.setRole(Role.CUSTOMER);
        user.setEnabled(enabled);
        return user;
    }

    @Test
    void setEnabledEmitsCustomerDisabledOnlyOnARealTransition() {
        User user = customer(true);
        when(userRepository.findById(customerId)).thenReturn(Optional.of(user));
        when(userRepository.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));

        userAdminService.setEnabled(customerId, false, adminId);

        assertThat(user.isEnabled()).isFalse();
        verify(auditLogService).log(eq(adminId), eq(AuditAction.CUSTOMER_DISABLED),
                eq(AuditTargetType.CUSTOMER), eq(customerId.toString()), any(), any());
    }

    @Test
    void setEnabledDoesNotAuditWhenTheStateIsUnchanged() {
        // "Read-only/no-op operations do not create unnecessary audit records" — setting
        // an already-enabled customer to enabled again is effectively a no-op.
        User user = customer(true);
        when(userRepository.findById(customerId)).thenReturn(Optional.of(user));
        when(userRepository.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));

        userAdminService.setEnabled(customerId, true, adminId);

        verify(auditLogService, never()).log(any(), any(), any(), any(), any(), any());
    }

    @Test
    void setEnabledRejectsAnUnknownCustomer() {
        when(userRepository.findById(customerId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> userAdminService.setEnabled(customerId, false, adminId))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void forceLogoutDelegatesToAuthServiceAndAuditsTheRevokedCount() {
        when(authService.forceLogout(customerId)).thenReturn(3);

        int revoked = userAdminService.forceLogout(customerId, adminId);

        assertThat(revoked).isEqualTo(3);
        verify(auditLogService).log(eq(adminId), eq(AuditAction.CUSTOMER_FORCE_LOGOUT),
                eq(AuditTargetType.CUSTOMER), eq(customerId.toString()), any(),
                eq(java.util.Map.of("sessionsRevoked", 3)));
    }

    @Test
    void forceLogoutStillAuditsWhenNoSessionsWereActive() {
        when(authService.forceLogout(customerId)).thenReturn(0);

        int revoked = userAdminService.forceLogout(customerId, adminId);

        assertThat(revoked).isEqualTo(0);
        verify(auditLogService).log(any(), eq(AuditAction.CUSTOMER_FORCE_LOGOUT), any(), any(), any(), any());
    }

    @Test
    void triggerPasswordResetNeverPutsATokenOrHashInTheAuditPayload() {
        userAdminService.triggerPasswordReset(customerId, adminId);

        verify(authService).adminTriggerPasswordReset(customerId);
        // Both the "before" and "after" payload args must be null — nothing about the
        // reset token/hash/expiry is ever passed to the audit log for this action.
        verify(auditLogService).log(eq(adminId), eq(AuditAction.CUSTOMER_PASSWORD_RESET_TRIGGERED),
                eq(AuditTargetType.CUSTOMER), eq(customerId.toString()), eq(null), eq(null));
    }

    @Test
    void detailRejectsAnUnknownCustomer() {
        when(userRepository.findById(customerId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> userAdminService.detail(customerId))
                .isInstanceOf(ResourceNotFoundException.class);
    }
}
