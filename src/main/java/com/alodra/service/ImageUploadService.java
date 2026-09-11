package com.alodra.service;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import com.alodra.controller.BannerController;
import com.alodra.controller.CategoryController;
import com.alodra.config.R2Config;

/**
 * The one place that talks to S3 for admin-uploaded images (products, categories,
 * banners) — same validation rules (JPEG/PNG/WEBP, 5MB max), same random-key naming,
 * same public-URL construction for all three, instead of each having its own copy.
 * ProductImageService, CategoryController, and BannerController all delegate here
 * rather than duplicating this logic — see the master-issue instruction against a
 * second image-storage mechanism.
 *
 * Phase 13 security fix: this used to trust MultipartFile#getContentType() as the
 * file-type check. That value comes straight from the multipart part's Content-Type
 * header, which the uploader sets — there is nothing server-verified about it. An
 * admin account (or anyone who got hold of an admin session) could have uploaded an
 * .html/.svg/.js file, or any other payload, by simply labeling the multipart part
 * "image/jpeg". Whether that's exploitable further depends on how the bucket serves
 * content (see this phase's audit report), but "the declared type happens to match a
 * real image" was never actually being checked — this class now sniffs the first
 * bytes of the file itself against each allowed format's magic-number signature and
 * classifies purely from that. The declared Content-Type is no longer consulted at
 * all, for the check or for what gets stored on the object (that's now the sniffed
 * type too) or for the file extension used in the storage key.
 *
 * Storage backend is Cloudflare R2 (see config.R2Config for the S3-compatible client
 * setup) — the admin UI never asks for a manual image URL for products, categories,
 * or banners; every image field is a browse/upload control (ImageUploadField on the
 * frontend) that calls the relevant upload endpoint, which delegates here, uploads to
 * R2, and returns the resulting URL for the caller to persist on the entity.
 */
@Service
@RequiredArgsConstructor
public class ImageUploadService {

    private static final long MAX_FILE_SIZE_BYTES = 5 * 1024 * 1024; // 5 MB

    private final S3Client s3Client;

    @Value("${app.r2.bucket:}")
    private String bucket;

    @Value("${app.r2.public-base-url:}")
    private String publicBaseUrl;

    /**
     * @param namespace top-level R2 "folder" for this kind of entity — "products",
     *                  "categories", or "banners" — so uploads for different entity
     *                  types never collide and stay easy to browse/audit in the bucket.
     * @param entityId  the owning entity's id, used the same way (as a path segment).
     */
    public String upload(String namespace, String entityId, MultipartFile file) {
        if (bucket == null || bucket.isBlank()) {
            throw new IllegalStateException("Image uploads aren't configured (R2_BUCKET is unset)");
        }
        if (publicBaseUrl == null || publicBaseUrl.isBlank()) {
            // Unlike AWS S3, an R2 bucket has no automatic public URL derivable from
            // just the bucket name — the R2 S3-API endpoint is for uploading, not
            // public serving. Failing clearly here beats silently returning a URL
            // that will 404 for every shopper who tries to view the image.
            throw new IllegalStateException(
                    "Image uploads aren't fully configured (R2_PUBLIC_BASE_URL is unset) — "
                            + "set it to an R2 custom domain or the bucket's r2.dev URL.");
        }
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("No file was uploaded");
        }
        // Cheap early reject on the declared size before reading the whole file into
        // memory below — this is a DoS/resource-exhaustion guard, not the authoritative
        // size check (that's bytes.length just after the read, which is what actually
        // arrived, not what the client claimed it would send).
        if (file.getSize() > MAX_FILE_SIZE_BYTES) {
            throw new IllegalArgumentException("Image must be under 5MB");
        }

        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException e) {
            throw new UncheckedIOException("Could not read the uploaded file", e);
        }
        if (bytes.length > MAX_FILE_SIZE_BYTES) {
            throw new IllegalArgumentException("Image must be under 5MB");
        }

        ImageFormat format = sniffFormat(bytes)
                .orElseThrow(() -> new IllegalArgumentException("Only JPEG, PNG, or WEBP images are allowed"));

        // Random key, not the original filename — avoids path traversal, collisions, and
        // leaking anything from the uploader's local filesystem into a public URL.
        String key = "%s/%s/%s.%s".formatted(namespace, entityId, UUID.randomUUID(), format.extension);

        try {
            s3Client.putObject(
                    PutObjectRequest.builder()
                            .bucket(bucket)
                            .key(key)
                            .contentType(format.mimeType) // sniffed type, never the client-declared one
                            .build(),
                    RequestBody.fromBytes(bytes)
            );
        } catch (software.amazon.awssdk.core.exception.SdkException e) {
            throw new IllegalStateException("Could not store the uploaded image", e);
        }

        return buildPublicUrl(key);
    }

    private enum ImageFormat {
        JPEG("image/jpeg", "jpg"),
        PNG("image/png", "png"),
        WEBP("image/webp", "webp");

        final String mimeType;
        final String extension;

        ImageFormat(String mimeType, String extension) {
            this.mimeType = mimeType;
            this.extension = extension;
        }
    }

    /**
     * Classifies purely from the file's own magic-number signature — the client-declared
     * Content-Type is never consulted here. This blocks the "upload anything, just claim
     * it's a JPEG" bypass; it does NOT protect against a well-formed image file that also
     * embeds a polyglot payload later in its bytes (e.g. a GIFAR-style file, or a JPEG
     * with trailing HTML). That residual risk — and why full re-encoding is the complete
     * fix but out of scope here — is called out in this phase's audit report.
     */
    private Optional<ImageFormat> sniffFormat(byte[] bytes) {
        if (startsWith(bytes, 0xFF, 0xD8, 0xFF)) {
            return Optional.of(ImageFormat.JPEG);
        }
        if (startsWith(bytes, 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A)) {
            return Optional.of(ImageFormat.PNG);
        }
        // WEBP: "RIFF" (bytes 0-3), 4 bytes of chunk size, then "WEBP" (bytes 8-11).
        if (bytes.length >= 12
                && startsWith(bytes, 'R', 'I', 'F', 'F')
                && bytes[8] == 'W' && bytes[9] == 'E' && bytes[10] == 'B' && bytes[11] == 'P') {
            return Optional.of(ImageFormat.WEBP);
        }
        return Optional.empty();
    }

    private boolean startsWith(byte[] bytes, int... signature) {
        if (bytes.length < signature.length) {
            return false;
        }
        for (int i = 0; i < signature.length; i++) {
            if ((bytes[i] & 0xFF) != (signature[i] & 0xFF)) {
                return false;
            }
        }
        return true;
    }

    private String buildPublicUrl(String key) {
        // publicBaseUrl is guaranteed non-blank here — validated at the top of upload().
        return publicBaseUrl.replaceAll("/$", "") + "/" + key;
    }

    public static List<String> allowedContentTypes() {
        return List.of("image/jpeg", "image/png", "image/webp");
    }

    public static long maxFileSizeBytes() {
        return MAX_FILE_SIZE_BYTES;
    }
}
