package com.alodra.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;

import java.net.URI;

import com.alodra.service.ImageUploadService;

/**
 * Cloudflare R2 client for all admin image uploads (products/categories/banners — see
 * com.alodra.service.ImageUploadService). R2 exposes an S3-compatible API, so this reuses
 * the AWS S3 SDK, but everything here is R2-specific, not "any S3-compatible backend":
 *
 * - Credentials are explicit static R2 Access Key ID/Secret (app.r2.access-key-id/
 *   secret-access-key — generated in the Cloudflare dashboard, NOT AWS IAM
 *   credentials), never the AWS default provider chain.
 * - Region is always "auto" — R2 doesn't have AWS-style regions; the SDK requires a
 *   region value be set, and "auto" is Cloudflare's documented placeholder for it.
 * - forcePathStyle is always on — required for R2's S3-API endpoint.
 * - The endpoint is either app.r2.endpoint directly (for pointing at a local
 *   S3-compatible stand-in during testing) or derived from app.r2.account-id as
 *   https://{account-id}.r2.cloudflarestorage.com, which is what every real R2 setup
 *   uses.
 *
 * If account-id/access-key-id/secret-access-key are all unset (nothing configured
 * yet), this bean still constructs successfully — placeholder credentials are used
 * instead of blank ones (which the AWS SDK rejects at construction time). The actual
 * failure happens at upload time in ImageUploadService, which checks app.r2.bucket
 * and fails with a clear message rather than a confusing SDK auth error on first use.
 */
@Configuration
public class R2Config {

    @Value("${app.r2.account-id:}")
    private String accountId;

    @Value("${app.r2.access-key-id:}")
    private String accessKeyId;

    @Value("${app.r2.secret-access-key:}")
    private String secretAccessKey;

    @Value("${app.r2.endpoint:}")
    private String endpointOverride;

    @Bean
    @Primary
    public S3Client s3Client() {
        String endpoint = (endpointOverride != null && !endpointOverride.isBlank())
                ? endpointOverride
                : (accountId != null && !accountId.isBlank()
                    ? "https://" + accountId + ".r2.cloudflarestorage.com"
                    : "https://unconfigured.invalid");

        // AwsBasicCredentials.create() throws on a blank access key/secret, which would
        // crash application startup entirely when R2 just isn't configured yet (e.g.
        // local dev before anyone has created R2 credentials). Substitute obviously-fake
        // placeholders in that case so the bean constructs — any real upload attempt
        // will then fail at request time with an R2 auth error, which is the intended
        // "not configured" behavior described above, not a fatal startup error.
        String effectiveAccessKeyId = (accessKeyId == null || accessKeyId.isBlank())
                ? "unconfigured" : accessKeyId;
        String effectiveSecretAccessKey = (secretAccessKey == null || secretAccessKey.isBlank())
                ? "unconfigured" : secretAccessKey;

        return S3Client.builder()
                .region(Region.of("auto"))
                .endpointOverride(URI.create(endpoint))
                .forcePathStyle(true)
                .credentialsProvider(StaticCredentialsProvider.create(
                        AwsBasicCredentials.create(effectiveAccessKeyId, effectiveSecretAccessKey)))
                .build();
    }
}
