package com.alodra.image;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.alodra.service.ImageUploadService;

@ExtendWith(MockitoExtension.class)
class ImageUploadServiceTest {

    @Mock
    private S3Client s3Client;

    @InjectMocks
    private ImageUploadService imageUploadService;

    // Real magic-number-prefixed byte content for each allowed format — the service now
    // classifies purely from these bytes, never from the declared Content-Type header,
    // so tests have to supply genuinely well-formed headers to exercise the happy path.
    private static final byte[] REAL_JPEG_BYTES = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0, 1, 2, 3};
    private static final byte[] REAL_PNG_BYTES =
            {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 1, 2, 3};
    private static final byte[] REAL_WEBP_BYTES =
            {'R', 'I', 'F', 'F', 0, 0, 0, 0, 'W', 'E', 'B', 'P', 0, 1};

    @BeforeEach
    void configureBucket() {
        ReflectionTestUtils.setField(imageUploadService, "bucket", "alodra-images");
        // R2 has no automatic public URL (unlike AWS S3's {bucket}.s3.amazonaws.com) —
        // this must always be explicitly configured, so the default test fixture sets
        // a realistic R2 custom-domain-style value; rejectsUploadWhenPublicBaseUrlNotConfigured
        // below specifically un-sets it to test that failure path.
        ReflectionTestUtils.setField(imageUploadService, "publicBaseUrl", "https://images.alodra.test");
    }

    @Test
    void rejectsUploadWhenBucketNotConfigured() {
        ReflectionTestUtils.setField(imageUploadService, "bucket", "");
        MockMultipartFile file = new MockMultipartFile("file", "a.png", "image/png", REAL_PNG_BYTES);

        assertThatThrownBy(() -> imageUploadService.upload("categories", "id-1", file))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("R2_BUCKET");
    }

    @Test
    void rejectsUploadWhenPublicBaseUrlNotConfigured() {
        // Priority: R2's S3-API endpoint is for uploads, not public serving — without an
        // explicit public base URL (a custom domain or the bucket's r2.dev URL), any
        // "successful" upload would return a URL that 404s for every shopper.
        ReflectionTestUtils.setField(imageUploadService, "publicBaseUrl", "");
        MockMultipartFile file = new MockMultipartFile("file", "a.png", "image/png", REAL_PNG_BYTES);

        assertThatThrownBy(() -> imageUploadService.upload("categories", "id-1", file))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("R2_PUBLIC_BASE_URL");
    }

    @Test
    void rejectsEmptyFile() {
        MockMultipartFile file = new MockMultipartFile("file", "a.png", "image/png", new byte[0]);

        assertThatThrownBy(() -> imageUploadService.upload("categories", "id-1", file))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsFileOverFiveMegabytes() {
        byte[] tooLarge = new byte[(int) ImageUploadService.maxFileSizeBytes() + 1];
        System.arraycopy(REAL_PNG_BYTES, 0, tooLarge, 0, REAL_PNG_BYTES.length);
        MockMultipartFile file = new MockMultipartFile("file", "a.png", "image/png", tooLarge);

        assertThatThrownBy(() -> imageUploadService.upload("banners", "id-1", file))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("5MB");
    }

    @Test
    void uploadsValidJpegAndReturnsAUrlUnderTheConfiguredPublicBaseUrl() {
        MockMultipartFile file = new MockMultipartFile("file", "a.jpg", "image/jpeg", REAL_JPEG_BYTES);
        when(s3Client.putObject(any(PutObjectRequest.class), any(software.amazon.awssdk.core.sync.RequestBody.class)))
                .thenReturn(PutObjectResponse.builder().build());

        String url = imageUploadService.upload("banners", "banner-42", file);

        assertThat(url).startsWith("https://images.alodra.test/banners/banner-42/");
        assertThat(url).endsWith(".jpg");
    }

    @Test
    void uploadsValidWebpAndReturnsANamespacedUrl() {
        MockMultipartFile file = new MockMultipartFile("file", "a.webp", "image/webp", REAL_WEBP_BYTES);
        when(s3Client.putObject(any(PutObjectRequest.class), any(software.amazon.awssdk.core.sync.RequestBody.class)))
                .thenReturn(PutObjectResponse.builder().build());

        String url = imageUploadService.upload("categories", "cat-1", file);

        assertThat(url).endsWith(".webp");
    }

    @Test
    void stripsATrailingSlashFromTheConfiguredPublicBaseUrl() {
        ReflectionTestUtils.setField(imageUploadService, "publicBaseUrl", "https://images.alodra.test/");
        MockMultipartFile file = new MockMultipartFile("file", "a.webp", "image/webp", REAL_WEBP_BYTES);
        when(s3Client.putObject(any(PutObjectRequest.class), any(software.amazon.awssdk.core.sync.RequestBody.class)))
                .thenReturn(PutObjectResponse.builder().build());

        String url = imageUploadService.upload("categories", "cat-1", file);

        assertThat(url).doesNotContain("//categories"); // no double slash from the trailing one
        assertThat(url).startsWith("https://images.alodra.test/categories/cat-1/");
    }

    // --- Phase 13 security regression tests: content-type header can no longer be trusted ---

    @Test
    void rejectsHtmlPayloadEvenWhenLabeledAsAnImage() {
        // The core vulnerability this phase fixed: an attacker can set any Content-Type
        // header they like on a multipart part. Before this fix, that header alone was
        // trusted as proof of file type — this file's actual bytes are plain HTML/script,
        // labeled "image/jpeg", and must now be rejected.
        byte[] htmlPayload = "<html><body><script>alert(document.cookie)</script></body></html>"
                .getBytes(java.nio.charset.StandardCharsets.UTF_8);
        MockMultipartFile file = new MockMultipartFile("file", "innocuous.jpg", "image/jpeg", htmlPayload);

        assertThatThrownBy(() -> imageUploadService.upload("products", "p-1", file))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("JPEG, PNG, or WEBP");
    }

    @Test
    void rejectsExecutablePayloadEvenWhenLabeledAsAnImage() {
        // A Windows PE executable's real magic bytes ("MZ...") mislabeled as a PNG.
        byte[] exePayload = {'M', 'Z', (byte) 0x90, 0, 3, 0, 0, 0};
        MockMultipartFile file = new MockMultipartFile("file", "totally-a-photo.png", "image/png", exePayload);

        assertThatThrownBy(() -> imageUploadService.upload("products", "p-1", file))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsSvgPayloadEvenWhenLabeledAsAnImage() {
        // SVG can carry <script> — a classic stored-XSS-via-"image"-upload vector.
        // "image/svg+xml" also isn't in the allow-list at all, but this test pins that
        // the rejection happens on the actual bytes, not only on the declared type.
        byte[] svgPayload = "<svg onload=\"alert(1)\"></svg>".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        MockMultipartFile file = new MockMultipartFile("file", "a.svg", "image/svg+xml", svgPayload);

        assertThatThrownBy(() -> imageUploadService.upload("products", "p-1", file))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void storesTheSniffedContentTypeOnR2NotTheClientDeclaredOne() {
        // File is really a PNG but the uploader declared "image/jpeg" — the object stored
        // in R2 must carry the sniffed type, not blindly forward whatever the client said.
        MockMultipartFile file = new MockMultipartFile("file", "a.jpg", "image/jpeg", REAL_PNG_BYTES);
        when(s3Client.putObject(any(PutObjectRequest.class), any(software.amazon.awssdk.core.sync.RequestBody.class)))
                .thenReturn(PutObjectResponse.builder().build());

        String url = imageUploadService.upload("products", "p-1", file);

        assertThat(url).endsWith(".png");
        var captor = org.mockito.ArgumentCaptor.forClass(PutObjectRequest.class);
        verify(s3Client).putObject(captor.capture(), any(software.amazon.awssdk.core.sync.RequestBody.class));
        assertThat(captor.getValue().contentType()).isEqualTo("image/png");
    }

    @Test
    void rejectsTruncatedFileThatIsShorterThanAnyMagicNumber() {
        MockMultipartFile file = new MockMultipartFile("file", "a.png", "image/png", new byte[]{1, 2});

        assertThatThrownBy(() -> imageUploadService.upload("products", "p-1", file))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
