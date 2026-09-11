package com.alodra.service;

/**
 * Thin abstraction over whichever SMS/WhatsApp provider actually sends the message —
 * MSG91, Twilio, AWS SNS, etc. Auth code (PhoneOtpService) depends only on this
 * interface, never on SmsNotificationService's provider-specific internals, so swapping
 * providers later doesn't touch authentication logic at all.
 */
public interface SmsService {
    void sendOtp(String normalizedPhone, String otp);
}
