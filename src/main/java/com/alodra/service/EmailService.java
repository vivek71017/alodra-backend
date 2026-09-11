package com.alodra.service;

import jakarta.mail.internet.MimeMessage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.MailException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;

import com.alodra.entity.Order;
import com.alodra.config.RazorpayConfig;

/**
 * Sends real emails over SMTP (works with SES, SendGrid, Mailgun, or plain Gmail SMTP
 * for testing — anything that speaks SMTP). If MAIL_HOST isn't set, falls back to
 * logging instead of failing, so the rest of the app still runs in environments that
 * haven't configured email yet — same pattern as RazorpayConfig.
 *
 * Production-readiness hardening: the fallback log used to always include the raw
 * OTP/password-reset-token/verification-token — logged unconditionally whenever
 * MAIL_HOST was blank (the DEFAULT state — spring.mail.host has no configured value
 * out of the box) and ALSO on every SMTP send failure, including in an otherwise fully
 * configured production environment hitting a transient SMTP error. Unlike
 * SmsNotificationService#sendOtp, which has always gated its equivalent dev-only OTP
 * log behind an explicit opt-in flag, this had no gate at all. Now mirrors that same
 * pattern: a safe, secret-free message is always what actually gets logged; the
 * raw-secret variant only logs at all when app.mail.dev-log-secrets is explicitly true
 * (default false, and this must never be true outside local development).
 */
@Component
public class EmailService {

    private static final Logger log = LoggerFactory.getLogger(EmailService.class);

    private final JavaMailSender mailSender;

    @Value("${app.mail.from}")
    private String fromAddress;

    @Value("${spring.mail.host:}")
    private String mailHost;

    // NEVER true outside local development. Logging a raw OTP/reset/verification token
    // is a production incident, not a debug convenience — see application.yml's comment
    // on this flag, and SmsNotificationService#devLogOtp for the same pattern.
    @Value("${app.mail.dev-log-secrets:false}")
    private boolean devLogSecrets;

    public EmailService(JavaMailSender mailSender) {
        this.mailSender = mailSender;
    }

    public void sendOtpEmail(String toEmail, String otp) {
        String subject = "Your Alodra verification code";
        String html = """
                <div style="font-family: 'Public Sans', Arial, sans-serif; max-width: 480px; margin: 0 auto; padding: 32px;">
                  <p style="font-family: Georgia, serif; font-size: 22px; letter-spacing: -0.5px; margin-bottom: 24px;">alodra</p>
                  <p style="color: #1C201A; font-size: 15px;">Your verification code is:</p>
                  <p style="font-family: 'Courier New', monospace; font-size: 32px; letter-spacing: 6px; font-weight: 600; margin: 16px 0;">%s</p>
                  <p style="color: #6E7266; font-size: 13px;">This code expires in 10 minutes. If you didn't request this, you can ignore this email.</p>
                </div>
                """.formatted(otp);
        send(toEmail, subject, html,
                "OTP delivery failed (SMTP not configured or send error) for " + toEmail,
                () -> "[DEV ONLY — never in production] OTP for " + toEmail + " — code: " + otp);
    }

    public void sendPasswordResetEmail(String toEmail, String rawToken) {
        String subject = "Reset your Alodra password";
        String html = """
                <div style="font-family: 'Public Sans', Arial, sans-serif; max-width: 480px; margin: 0 auto; padding: 32px;">
                  <p style="font-family: Georgia, serif; font-size: 22px; letter-spacing: -0.5px; margin-bottom: 24px;">alodra</p>
                  <p style="color: #1C201A; font-size: 15px;">Use this code to reset your password:</p>
                  <p style="font-family: 'Courier New', monospace; font-size: 20px; letter-spacing: 2px; font-weight: 600; margin: 16px 0; word-break: break-all;">%s</p>
                  <p style="color: #6E7266; font-size: 13px;">This code expires in 30 minutes. If you didn't request this, you can ignore this email.</p>
                </div>
                """.formatted(rawToken);
        send(toEmail, subject, html,
                "Password reset email delivery failed (SMTP not configured or send error) for " + toEmail,
                () -> "[DEV ONLY — never in production] Password reset for " + toEmail + " — token: " + rawToken);
    }

    public void sendVerificationEmail(String toEmail, String rawToken) {
        // Reserved for a link-based (as opposed to OTP-based) verification flow, if ever
        // needed alongside OTP — not currently called anywhere.
        send(toEmail, "Verify your Alodra account", "<p>Verification token: " + rawToken + "</p>",
                "Verification email delivery failed (SMTP not configured or send error) for " + toEmail,
                () -> "[DEV ONLY — never in production] Verify " + toEmail + " — token: " + rawToken);
    }

    public void sendOrderConfirmation(String toEmail, String orderIdShort, String itemsHtml, String total) {
        String subject = "Your Alodra order is confirmed — #" + orderIdShort;
        String html = """
                <div style="font-family: 'Public Sans', Arial, sans-serif; max-width: 480px; margin: 0 auto; padding: 32px;">
                  <p style="font-family: Georgia, serif; font-size: 22px; letter-spacing: -0.5px; margin-bottom: 24px;">alodra</p>
                  <p style="color: #1C201A; font-size: 15px;">Thanks — your order <strong>#%s</strong> is confirmed.</p>
                  <table style="width: 100%%; border-collapse: collapse; margin: 20px 0; font-size: 13px;">%s</table>
                  <p style="color: #1C201A; font-size: 15px; font-weight: 600; border-top: 1px solid #D8D9CD; padding-top: 12px;">Total: ₹%s</p>
                  <p style="color: #6E7266; font-size: 13px; margin-top: 20px;">We'll email you again once your order ships. You can also track it any time from your account or the Track Order page.</p>
                </div>
                """.formatted(orderIdShort, itemsHtml, total);
        // No secret involved in an order confirmation — a single safe fallback message
        // covers both the "SMTP not configured" and "send failed" cases; nothing here
        // needs the dev-log-secrets gate.
        send(toEmail, subject, html,
                "Order confirmation email delivery failed (SMTP not configured or send error) for order #" + orderIdShort,
                null);
    }

    /**
     * @param safeFallbackMessage   always logged when the real send doesn't happen —
     *                              must never contain an OTP/token/password.
     * @param secretFallbackSupplier lazily builds the raw-secret dev-only variant; only
     *                              invoked (and only logged) when devLogSecrets is true.
     *                              null for messages with no secret to gate at all.
     */
    private void send(String toEmail, String subject, String html,
                       String safeFallbackMessage, java.util.function.Supplier<String> secretFallbackSupplier) {
        if (mailHost == null || mailHost.isBlank()) {
            // No SMTP configured — don't block the caller's transaction on a mail send
            // that was never going to happen; make it visible in logs instead.
            log.info(safeFallbackMessage);
            logSecretFallbackIfDevOptedIn(secretFallbackSupplier);
            return;
        }
        try {
            MimeMessage message = mailSender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(message, false, "UTF-8");
            helper.setFrom(fromAddress);
            helper.setTo(toEmail);
            helper.setSubject(subject);
            helper.setText(html, true);
            mailSender.send(message);
        } catch (MailException | jakarta.mail.MessagingException e) {
            // A failed send shouldn't fail registration/reset — log it loudly so it's
            // caught in monitoring, but let the user proceed (e.g. resend-otp exists).
            // Never the exception's stack trace here either — e.getMessage() only.
            log.error("Failed to send email to {}: {}", toEmail, e.getMessage());
            log.info(safeFallbackMessage);
            logSecretFallbackIfDevOptedIn(secretFallbackSupplier);
        }
    }

    private void logSecretFallbackIfDevOptedIn(java.util.function.Supplier<String> secretFallbackSupplier) {
        if (devLogSecrets && secretFallbackSupplier != null) {
            log.info(secretFallbackSupplier.get());
        }
    }
}
