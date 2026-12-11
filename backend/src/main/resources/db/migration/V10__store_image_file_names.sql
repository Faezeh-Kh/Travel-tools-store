-- Images are now uploaded through the admin API and stored by the backend (ImageStorage). The database keeps only
-- the stored file's name; responses build the URL from app.media.url-prefix, so moving the files (another host, a
-- CDN) is a configuration change and doesn't touch stored rows - including order snapshots.

-- products.images: ["/some/path/name.webp", ...] -> [{"file": "name.webp", "alt": null}, ...], order kept. The
-- first image is the product's main one. Production rows are empty (V4); the dev seed stored paths.
UPDATE products
SET images = COALESCE(
        (SELECT jsonb_agg(jsonb_build_object('file', regexp_replace(e.value, '^.*/', ''), 'alt', NULL)
                          ORDER BY e.position)
         FROM jsonb_array_elements_text(images) WITH ORDINALITY AS e(value, position)),
        '[]'::jsonb);

-- At most 8 images per product (AdminProductImageService checks this first, under the product lock). CASE because
-- jsonb_array_length fails on a non-array and AND doesn't guarantee evaluation order.
ALTER TABLE products
    ADD CONSTRAINT chk_products_images
        CHECK (CASE WHEN jsonb_typeof(images) = 'array' THEN jsonb_array_length(images) <= 8 ELSE FALSE END);

ALTER TABLE categories RENAME COLUMN image_url TO image_file;
UPDATE categories SET image_file = regexp_replace(image_file, '^.*/', '') WHERE image_file IS NOT NULL;

UPDATE order_items SET product_image = regexp_replace(product_image, '^.*/', '') WHERE product_image IS NOT NULL;
