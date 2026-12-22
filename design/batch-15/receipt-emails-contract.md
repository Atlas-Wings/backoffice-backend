# Booking emails that look like the form's receipt (owner, 2026-12-22)

## Emails today (before this change)

| email | to | when |
|---|---|---|
| "Your Atlas Wings booking AW-… is confirmed" (plain text in a paragraph) | the customer | only when an online payment succeeds (Stripe webhook) |
| "Payment link for your Atlas Wings booking AW-…" | the customer | staff send a payment link (booking › Payment link › Send by email) |
| Invite, password reset, … | users | account actions |
| (none) | staff | there was **no** "new booking" email |

## After this change

| email | to | when |
|---|---|---|
| **Booking confirmed** (receipt) | the booking's customer email (none = not sent) | (1) an online payment succeeds, or (2) staff confirm a New booking (NEW → CONFIRMED) |
| **New booking** (receipt + customer contact + "Open in the back office") | every active OWNER and MANAGER | a form booking is saved with "Send request" (booking form or transfer form), or a "Pay" booking is paid. An unpaid "Pay" booking that runs out sends nothing. |

- Both are sent after the database commit. A mail error is logged, and it never undoes the booking.
- The payment link email and the account emails do not change.

## The receipt (both emails)

The layout is the form's summary card, centred on a light grey background (`#f4f4f5`), with a maximum width of 560 px:

1. **Brand logo** above the card, linking to the brand's website. A brand without an uploaded logo shows its name as text.
2. **Card header**:
   - the product's main image as the header, with the product name in white over a dark gradient;
   - Outlook desktop shows a teal (`#008768`) header with the name instead;
   - a product with no image shows the teal header.
3. **When block**:
   - the date tile (weekday / day number / month, with teal letters);
   - next to it: the option, the start time (or the open hours), people ("2 travelers", "1 adult, 2 children", "Seats (Van)"), pickup, and drop-off.
4. **Free cancellation until** `Sat 3 Jan, 09:00`, in green. It is shown only when the product has free cancellation; the time is the trip start minus 24/48/72 h, in Casablanca time.
5. **Price lines**, with the same labels as the booking:
   - tickets, for example "Travelers × 4 (€90 each)" or "Adult  2 × €20";
   - pickup zone;
   - drop-off zone;
   - guide;
   - each add-on.
6. **Total**: the old price is struck through when the day price is lower.
7. **Payment lines**:
   - "Paid online" (when anything was paid);
   - "Left to pay on the day (to your driver or guide)" (when there is something left);
   - with nothing paid: "Pay on the day (to your driver or guide)".
8. **Reference** `AW-XXXXX` in monospace.
9. **"Help on WhatsApp"** button (teal) to `https://wa.me/<form settings help number>`. It is shown only when the number is set. The URL holds no booking or personal data.

Staff email only: a box with the customer's name, phone and email, the source, and an "Open in the back office" button (`<APP_BASE_URL>/bookings?booking=<id>`; the id is not personal data).

### Email-safe rules

- Tables only, with inline CSS.
- Fonts: `'Plus Jakarta Sans', -apple-system, 'Segoe UI', Roboto, Helvetica, Arial, sans-serif`.
- Absolute `https` image URLs: `<form site>/api/public/products/{id}/image?brand=…&v=…` and `/api/public/brands/{publicId}/logo`. The form site is the product's booking form URL, else `app.public-form.base-url` (default `https://book.atlaswings.ma`). These URLs hold no personal data.
- `color-scheme: light` meta, and an explicit background on every cell (safe in dark mode).
- A rounded card. There are no zig-zag edges, which are not safe in email: a dashed "ticket" line separates the price part instead.
- A plain-text part with the same content.
