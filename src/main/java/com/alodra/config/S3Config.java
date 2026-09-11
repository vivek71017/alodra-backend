package com.alodra.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;

import java.net.URI;

import com.alodra.service.ImageUploadService;

/**
 * Generic AWS S3 client, kept separate from com.alodra.config.R2Config's client.
 *
 * NOTE: not currently injected anywhere in the app — ImageUploadService (the only
 * S3Client consumer today) uses R2Config's "s3Client" bean instead, since all admin
 * image uploads go to Cloudflare R2, not AWS S3. This bean is here for a future
 * real-AWS-S3 use case; if you add one, @Autowired/@Qualifier it as "awsS3Client"
 * explicitly, since there are now two S3Client beans in the context and
 * type-only autowiring would be ambiguous.
 *
 * S3Client picks up credentials via the default AWS provider chain (env vars
 * AWS_ACCESS_KEY_ID/AWS_SECRET_ACCESS_KEY, ~/.aws/credentials, an EC2/ECS instance role,
 * etc.) — nothing is hardcoded here. app.s3.endpoint is only for pointing at an
 * S3-compatible local service (e.g. MinIO) during development; leave it unset for real AWS.
 */
@Configuration
public class S3Config {

    @Value("${app.s3.region:us-east-1}")
    private String region;

    @Value("${app.s3.endpoint:}")
    private String endpointOverride;

    @Bean(name = "awsS3Client")
    public S3Client awsS3Client() {
        var builder = S3Client.builder().region(Region.of(region));
        if (endpointOverride != null && !endpointOverride.isBlank()) {
            builder = builder.endpointOverride(URI.create(endpointOverride)).forcePathStyle(true);
        }
        return builder.build();
    }
}
