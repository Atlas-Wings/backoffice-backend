-- Optional phone number (set on invite). Stored normalised: an optional + then 8 to 15 digits.
ALTER TABLE users ADD COLUMN phone VARCHAR(16);
