-- Phase 9: admin banner image upload/preview replaces the raw "Image URL" text field
-- (same change already made for products/categories via ImageUploadService). That flow
-- creates the banner first, then uploads its image against the now-known banner id
-- (POST /api/v1/admin/banners/{id}/image) — the exact same two-step pattern
-- ProductController#uploadImage already uses. banners.image_url was NOT NULL
-- (V12__banners_and_settings.sql), which blocked that: a banner had to be created with
-- a real URL already in hand. products.image_url has never had a NOT NULL constraint
-- for this same reason. Relaxing this one column, not removing it or any other
-- constraint on the table.
alter table banners alter column image_url drop not null;
