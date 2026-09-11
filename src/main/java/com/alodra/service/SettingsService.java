package com.alodra.service;

import com.alodra.entity.AppSetting;
import com.alodra.enums.AuditAction;
import com.alodra.enums.AuditTargetType;
import com.alodra.repository.AppSettingRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

@Service
@RequiredArgsConstructor
public class SettingsService {

    private final AppSettingRepository settingRepository;
    private final AuditLogService auditLogService;

    /**
     * Known application settings.
     *
     * Each entry is:
     *
     *     key -> [category, defaultValue]
     *
     * These defaults are used when a setting has not yet been explicitly
     * stored in the database.
     *
     * IMPORTANT:
     *
     * Authentication settings intentionally default to "true".
     *
     * This is required for backward compatibility because existing users
     * may already rely on email/password, email OTP, phone OTP, or Google
     * authentication. Deploying a new authentication-settings feature
     * must not accidentally disable an existing login method.
     */
    private static final Map<String, String[]> DEFAULTS = Map.ofEntries(

            // ============================================================
            // AUTHENTICATION
            // ============================================================

            Map.entry(
                    "auth.google_enabled",
                    new String[]{"auth", "true"}
            ),

            Map.entry(
                    "auth.email_password_enabled",
                    new String[]{"auth", "true"}
            ),

            Map.entry(
                    "auth.email_otp_enabled",
                    new String[]{"auth", "true"}
            ),

            Map.entry(
                    "auth.phone_otp_enabled",
                    new String[]{"auth", "true"}
            ),


            // ============================================================
            // INVENTORY
            // ============================================================

            Map.entry(
                    "inventory.low_stock_threshold",
                    new String[]{"inventory", "5"}
            ),


            // ============================================================
            // SHIPPING
            // ============================================================

            Map.entry(
                    "shipping.flat_rate",
                    new String[]{"shipping", "50"}
            ),

            Map.entry(
                    "shipping.free_above",
                    new String[]{"shipping", "499"}
            ),


            // ============================================================
            // PAYMENT
            // ============================================================

            Map.entry(
                    "payment.razorpay_enabled",
                    new String[]{"payment", "true"}
            ),


            // ============================================================
            // HOMEPAGE / PRODUCT BADGES
            // ============================================================

            Map.entry(
                    "homepage.new_arrival_days",
                    new String[]{"homepage", "30"}
            ),

            Map.entry(
                    "homepage.promo_message",
                    new String[]{"homepage", ""}
            ),


            // ============================================================
            // BRAND
            // ============================================================

            Map.entry(
                    "brand.name",
                    new String[]{"brand", "Alodra"}
            ),

            Map.entry(
                    "brand.tagline",
                    new String[]{"brand", "Skincare, one active at a time."}
            ),

            Map.entry(
                    "brand.description",
                    new String[]{
                            "brand",
                            "Alodra formulates skincare around a single active ingredient per product, dosed at the concentration that's actually shown to work."
                    }
            ),

            Map.entry(
                    "brand.logo_url",
                    new String[]{"brand", ""}
            ),

            Map.entry(
                    "brand.social_instagram",
                    new String[]{"brand", ""}
            ),

            Map.entry(
                    "brand.social_facebook",
                    new String[]{"brand", ""}
            ),

            Map.entry(
                    "brand.social_pinterest",
                    new String[]{"brand", ""}
            ),


            // ============================================================
            // CONTACT
            // ============================================================

            Map.entry(
                    "contact.support_email",
                    new String[]{"contact", ""}
            ),

            Map.entry(
                    "contact.support_phone",
                    new String[]{"contact", ""}
            ),

            Map.entry(
                    "contact.address",
                    new String[]{"contact", ""}
            ),

            Map.entry(
                    "contact.hours",
                    new String[]{"contact", ""}
            )
    );


    /**
     * Keys that are known to the application.
     *
     * Keeping this as a derived set prevents the list from drifting away
     * from DEFAULTS.
     */
    private static final Set<String> KNOWN_KEYS =
            DEFAULTS.keySet();


    /**
     * Secret-shaped settings must never be stored in app_settings.
     *
     * Secrets belong in environment variables / secret managers.
     *
     * This protects against accidentally putting things such as:
     *
     *     jwt.secret
     *     db.password
     *     razorpay.key_secret
     *     google.client_secret
     *
     * into the database and audit log.
     */
    private static final Pattern SECRET_SHAPED_KEY =
            Pattern.compile(
                    "(?i)secret|password|private_key|client_secret"
            );


    // ============================================================
    // GET SETTINGS BY CATEGORY
    // ============================================================

    @Transactional(readOnly = true)
    public Map<String, String> getByCategory(
            String category
    ) {

        Map<String, String> result =
                new LinkedHashMap<>();

        /*
         * First load documented defaults.
         *
         * This guarantees a fresh installation still has a complete
         * usable configuration even before an admin has saved anything.
         */
        DEFAULTS.forEach((key, metadata) -> {

            String defaultCategory = metadata[0];

            if (defaultCategory.equals(category)) {

                result.put(
                        key,
                        metadata[1]
                );
            }
        });


        /*
         * Load normally categorized database values.
         *
         * Explicit database values override defaults.
         */
        settingRepository
                .findByCategory(category)
                .forEach(setting ->
                        result.put(
                                setting.getKey(),
                                setting.getValue()
                        )
                );


        /*
         * Compatibility recovery:
         *
         * Older versions of this service could store known keys under
         * "custom" because DEFAULTS was empty.
         *
         * Therefore we also load known keys directly by ID.
         *
         * This prevents an already-existing production database from
         * losing an admin setting merely because its category was wrong
         * in an earlier deployment.
         */
        List<String> categoryKeys =
                DEFAULTS.entrySet()
                        .stream()
                        .filter(entry ->
                                category.equals(
                                        entry.getValue()[0]
                                )
                        )
                        .map(Map.Entry::getKey)
                        .toList();

        if (!categoryKeys.isEmpty()) {

            settingRepository
                    .findAllById(categoryKeys)
                    .forEach(setting ->
                            result.put(
                                    setting.getKey(),
                                    setting.getValue()
                            )
                    );
        }

        return result;
    }


    // ============================================================
    // GET SETTINGS BY SPECIFIC KEYS
    // ============================================================

    /**
     * Returns only the explicitly requested keys.
     *
     * This method is used by public settings endpoints.
     *
     * It intentionally does NOT expose an entire settings category.
     *
     * For example, BrandSettingsService can request:
     *
     *     brand.name
     *     brand.tagline
     *     shipping.free_above
     *
     * without accidentally exposing:
     *
     *     auth.*
     *     payment.*
     *     tax.*
     *     secret-shaped settings
     */
    @Transactional(readOnly = true)
    public Map<String, String> getByKeys(
            Set<String> keys
    ) {

        Map<String, String> result =
                new LinkedHashMap<>();

        /*
         * Add defaults first.
         */
        for (String key : keys) {

            String[] metadata =
                    DEFAULTS.get(key);

            if (metadata != null) {

                result.put(
                        key,
                        metadata[1]
                );
            }
        }


        /*
         * Explicit database values override defaults.
         */
        settingRepository
                .findAllById(keys)
                .forEach(setting ->
                        result.put(
                                setting.getKey(),
                                setting.getValue()
                        )
                );

        return result;
    }


    // ============================================================
    // SET SETTING WITHOUT AUDIT USER
    // ============================================================

    @Transactional
    public void set(
            String key,
            String value
    ) {

        set(
                key,
                value,
                null
        );
    }


    // ============================================================
    // SET SETTING
    // ============================================================

    @Transactional
    public void set(
            String key,
            String value,
            UUID adminUserId
    ) {

        /*
         * Never allow secret-shaped keys into app_settings.
         */
        if (
                key == null
                        || SECRET_SHAPED_KEY
                        .matcher(key)
                        .find()
        ) {

            throw new IllegalArgumentException(
                    "Refusing to store a secret-shaped setting key (\""
                            + key
                            + "\") — secrets belong in environment/secret-manager configuration, not application settings."
            );
        }


        /*
         * Determine the correct category.
         *
         * Known application keys use their documented category.
         *
         * Unknown business settings remain supported through the
         * generic "custom" category.
         */
        String[] metadata =
                DEFAULTS.get(key);

        String category =
                metadata != null
                        ? metadata[0]
                        : "custom";


        /*
         * Load existing setting if present.
         *
         * Otherwise create it.
         */
        AppSetting setting =
                settingRepository
                        .findById(key)
                        .orElseGet(() -> {

                            AppSetting newSetting =
                                    new AppSetting();

                            newSetting.setKey(key);

                            return newSetting;
                        });


        /*
         * IMPORTANT:
         *
         * Always repair the category for known keys.
         *
         * This fixes rows created by the old implementation where
         * known keys could have been stored under "custom".
         */
        setting.setCategory(category);


        /*
         * Determine the previous effective value.
         *
         * If there was a stored value, use it.
         *
         * Otherwise use the documented default.
         */
        String previousValue;

        if (setting.getValue() != null) {

            previousValue =
                    setting.getValue();

        } else if (metadata != null) {

            previousValue =
                    metadata[1];

        } else {

            previousValue = null;
        }


        /*
         * Save the new value.
         */
        setting.setValue(value);

        settingRepository.save(setting);


        /*
         * Audit only when an authenticated admin initiated the change.
         */
        if (adminUserId != null) {

            auditLogService.log(
                    adminUserId,
                    AuditAction.SETTINGS_CHANGED,
                    AuditTargetType.SETTINGS,
                    key,

                    Map.of(
                            "key",
                            key,

                            "value",
                            String.valueOf(
                                    previousValue
                            )
                    ),

                    Map.of(
                            "key",
                            key,

                            "value",
                            value
                    )
            );
        }
    }
}