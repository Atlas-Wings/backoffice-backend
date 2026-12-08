-- The public booking form (book.atlaswings.ma): a request is a NEW booking with source FORM. What the form
-- sends that has no column of its own is kept here, as sent and checked:
-- {messaging: {app, handle}, language, productName, tracking: {utm_source, utm_medium, utm_campaign, utm_term,
--  utm_content, aw_ch, firstSeenAt}, browser: {language, timeZone}}. NULL for manual bookings.
ALTER TABLE bookings ADD COLUMN form_details JSONB;
