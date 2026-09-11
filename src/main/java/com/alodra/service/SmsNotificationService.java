package com.alodra.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Stand-in for a real SMS/WhatsApp provider (Twilio, MSG91, Gupshup). Swap the body of
 * these methods for an actual API call — nothing else needs to change, since callers
 * only depend on the SmsService interface (same pattern as EmailService).
 *
 * Deliberately does not throw on failure — a notification going missing shouldn't ever
 * roll back or block the order-status change (or OTP send) that triggered it; a phone
 * OTP send that silently fails to actually reach the carrier will simply show up to the
 * user as "I never got a code", which is a support/reliability problem to monitor for,
 * not a security one — PhoneOtpService never treats "we called sendOtp" as "the user is
 * now verified".
 */
@Component
public class SmsNotificationService implements SmsService {

    private static final Logger log = LoggerFactory.getLogger(SmsNotificationService.class);

    @Value("${app.sms.provider:}")
    private String provider;

    // NEVER true outside local development. Logging the raw OTP is a production
    // incident, not a debug convenience — see application.yml's comment on this flag.
    @Value("${app.sms.dev-log-otp:false}")
    private boolean devLogOtp;

    public void sendOrderStatusUpdate(String phone, String orderIdShort, String status) {
        if (provider == null || provider.isBlank()) {
            log.info("[stub sms] {} — order {} is now {}", phone, orderIdShort, status);
            return;
        }
        // TODO: real provider call goes here once app.sms.provider is set.
        log.info("[sms:{}] {} — order {} is now {}", provider, phone, orderIdShort, status);
    }

    @Override
    public void sendOtp(String phone, String otp) {
        if (devLogOtp) {
            // Explicit opt-in only (app.sms.dev-log-otp / SMS_DEV_LOG_OTP) — lets local
            // dev complete the phone-login flow without a real SMS provider configured.
            log.info("[DEV ONLY — never in production] OTP for {} — code: {}", maskPhone(phone), otp);
        } else {
            log.info("Phone OTP send requested for {}", maskPhone(phone));
        }

        if (provider == null || provider.isBlank()) {
            return;
        }
        // TODO: real provider call goes here once app.sms.provider is set. The raw
        // `otp` value is passed to the provider API call itself, not logged again here.
    }

    private String maskPhone(String phone) {
        if (phone == null || phone.length() < 4) {
            return "***";
        }
        return "*".repeat(Math.max(0, phone.length() - 4)) + phone.substring(phone.length() - 4);
    }
}

