package com.alodra.service;

import com.alodra.dto.AddressDto;
import com.alodra.repository.AddressRepository;
import com.alodra.enums.AuditAction;
import com.alodra.service.AuditLogService;
import com.alodra.enums.AuditTargetType;
import com.alodra.service.AuthService;
import com.alodra.exception.ResourceNotFoundException;
import com.alodra.dto.OrderDto;
import com.alodra.repository.OrderRepository;
import com.alodra.dto.ReviewDto;
import com.alodra.repository.ReviewRepository;
import com.alodra.dto.WishlistDto;
import com.alodra.service.WishlistService;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;
import java.util.UUID;

import com.alodra.entity.User;
import com.alodra.controller.UserController;
import com.alodra.dto.UserDto;
import com.alodra.repository.UserRepository;

/**
 * The customer-admin equivalent of ProductService/OrderService/etc. — introduced this
 * phase because UserController's needs outgrew "one repository, two simple methods"
 * (Phase 1's justification for keeping the audit call directly in the controller no
 * longer holds now that customer detail aggregates five other modules' data and two
 * new sensitive actions exist). Every method that changes something calls
 * AuditLogService itself, in the same pattern as every other *Service in this codebase
 * — never a raw entity in an audit payload, only the same DTOs returned to the API
 * caller or a small hand-built map of just the changed fields.
 */
@Service
@RequiredArgsConstructor
public class UserAdminService {

    private final UserRepository userRepository;
    private final OrderRepository orderRepository;
    private final AddressRepository addressRepository;
    private final ReviewRepository reviewRepository;
    private final WishlistService wishlistService;
    private final AuthService authService;
    private final AuditLogService auditLogService;

    @Transactional(readOnly = true)
    public Page<UserDto.CustomerResponse> search(String query, Boolean enabled, Boolean emailVerified, Pageable pageable) {
        String normalizedQuery = (query == null || query.isBlank()) ? null : query.trim();
        return userRepository.search(normalizedQuery, enabled, emailVerified, pageable)
                .map(UserDto.CustomerResponse::from);
    }

    @Transactional(readOnly = true)
    public UserDto.CustomerDetailResponse detail(UUID customerId) {
        User user = userRepository.findById(customerId)
                .orElseThrow(() -> new ResourceNotFoundException("Customer not found: " + customerId));

        var orders = orderRepository.findByUserId(customerId, PageRequest.of(0, 50, Sort.by("createdAt").descending()))
                .map(OrderDto.Response::from)
                .getContent();

        var addresses = addressRepository.findByUserIdOrderByIsDefaultDescCreatedAtDesc(customerId).stream()
                .map(AddressDto.Response::from)
                .toList();

        WishlistDto.Response wishlist = wishlistService.list(customerId);

        var reviews = reviewRepository.findByUserIdOrderByCreatedAtDesc(customerId).stream()
                .map(ReviewDto.Response::from)
                .toList();

        return new UserDto.CustomerDetailResponse(
                UserDto.CustomerResponse.from(user),
                orders,
                addresses,
                wishlist,
                reviews,
                UserDto.ActivitySummary.from(user)
        );
    }

    @Transactional
    public UserDto.CustomerResponse setEnabled(UUID customerId, boolean enabled, UUID adminUserId) {
        User user = userRepository.findById(customerId)
                .orElseThrow(() -> new ResourceNotFoundException("Customer not found: " + customerId));
        boolean wasEnabled = user.isEnabled();
        user.setEnabled(enabled);
        UserDto.CustomerResponse result = UserDto.CustomerResponse.from(userRepository.save(user));
        if (wasEnabled != enabled) {
            AuditAction action = enabled ? AuditAction.CUSTOMER_ENABLED : AuditAction.CUSTOMER_DISABLED;
            auditLogService.log(adminUserId, action, AuditTargetType.CUSTOMER, customerId.toString(),
                    Map.of("enabled", wasEnabled), Map.of("enabled", enabled));
        }
        return result;
    }

    /**
     * @return how many sessions were actually revoked, so the controller/frontend can
     *         show "3 active sessions revoked" instead of an unconditional generic
     *         success message even when the customer had no active sessions at all.
     */
    @Transactional
    public int forceLogout(UUID customerId, UUID adminUserId) {
        int revokedCount = authService.forceLogout(customerId);
        auditLogService.log(adminUserId, AuditAction.CUSTOMER_FORCE_LOGOUT, AuditTargetType.CUSTOMER,
                customerId.toString(), null, Map.of("sessionsRevoked", revokedCount));
        return revokedCount;
    }

    @Transactional
    public void triggerPasswordReset(UUID customerId, UUID adminUserId) {
        // Deliberately audited BEFORE the email is sent, inside the same transaction as
        // AuthService#adminTriggerPasswordReset's token write — if the audit write
        // fails, the whole transaction (including the token that was about to be
        // emailed) rolls back together, consistent with every other audited action in
        // this codebase never letting the business change and its audit record diverge.
        // No token value, hash, or any reset-flow internals enter the audit payload —
        // just the fact that this admin triggered a reset for this customer.
        authService.adminTriggerPasswordReset(customerId);
        auditLogService.log(adminUserId, AuditAction.CUSTOMER_PASSWORD_RESET_TRIGGERED, AuditTargetType.CUSTOMER,
                customerId.toString(), null, null);
    }
}
