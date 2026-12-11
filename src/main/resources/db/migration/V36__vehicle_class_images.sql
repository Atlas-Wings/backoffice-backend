-- Vehicle class images (design/vehicle-class-images): 0 to 10 per class, in order; the first is the cover.
-- The bytes are in the image storage (like product images, same folder and backups); here the order,
-- the key and the size. width/height read from the file header (null if unknown).
CREATE TABLE vehicle_class_images (
    id               UUID          PRIMARY KEY,
    vehicle_class_id UUID          NOT NULL REFERENCES vehicle_classes (id) ON DELETE CASCADE,
    position         INTEGER       NOT NULL,
    content_type     VARCHAR(20)   NOT NULL,
    size_bytes       INTEGER       NOT NULL,
    width            INTEGER,
    height           INTEGER,
    storage_key      VARCHAR(200)  NOT NULL,
    created_at       TIMESTAMPTZ   NOT NULL
);

CREATE INDEX vehicle_class_images_class_idx ON vehicle_class_images (vehicle_class_id, position);
