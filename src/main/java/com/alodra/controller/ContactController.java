package com.alodra.controller;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import jakarta.validation.Valid;

import com.alodra.service.EmailService;
import com.alodra.service.SmsNotificationService;

@RestController
@RequestMapping("/api/v1/contact")
@RequiredArgsConstructor
@Validated
public class ContactController {

    private static final Logger log = LoggerFactory.getLogger(ContactController.class);

    private final JavaMailSender mailSender;

    @Value("${app.mail.from}")
    private String from;

    @Value("${app.contact.recipient:}")
    private String recipient;

    public record ContactRequest(
            @NotBlank @Size(max = 120) String name,
            @NotBlank @Email String email,
            @NotBlank @Size(max = 2000) String message
    ) {}

    @PostMapping
    public ResponseEntity<Void> submit(@Valid @RequestBody ContactRequest request) {
        if (recipient == null || recipient.isBlank()) {
            // Same fallback pattern as EmailService/SmsNotificationService — log instead
            // of failing the request when nothing is configured yet.
            log.info("[stub contact] {} <{}>: {}", request.name(), request.email(), request.message());
            return ResponseEntity.ok().build();
        }

        try {
            SimpleMailMessage mail = new SimpleMailMessage();
            mail.setFrom(from);
            mail.setTo(recipient);
            mail.setReplyTo(request.email());
            mail.setSubject("Alodra contact form — " + request.name());
            mail.setText(request.message());
            mailSender.send(mail);
        } catch (Exception e) {
            log.error("Failed to send contact form email", e);
            // Don't leak SMTP failure details to the client — just accept the submission.
        }
        return ResponseEntity.ok().build();
    }
}
