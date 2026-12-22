# Batch 14: pay on the booking form page (Stripe Payment Element)

Owner (2026-12-22): the customer never leaves the booking form. Card fields (plus Apple Pay / Google Pay when the
device has them) sit inside the form; PayPal is shown as "coming soon" (form only, no backend).

Only the **booking form** (`POST /api/public/requests`) moves to PaymentIntents. Unchanged:
- staff payment links (`payment-link-sheet`): still a Stripe Checkout page;
- the transfer form: still a Stripe Checkout redirect (for now).

## 1. Server setting (env, never in git)

New env `STRIPE_PUBLISHABLE_KEY` (`pk_test_...` / `pk_live_...`), beside `STRIPE_SECRET_KEY` and
`STRIPE_WEBHOOK_SECRET`. Online payment on the booking form needs **both** keys; without the publishable key the
form keeps "Send request" only.

## 2. GET /api/public/form

`formSettings.payment` gets 2 fields (only when `available` is true):

```json
"payment": { "available": true, "timeToPayMinutes": 30,
             "publishableKey": "pk_test_...", "mode": "test" }
```

`mode`: `"test"` or `"live"` (from the key). The form calls `loadStripe(publishableKey)`.

## 3. The form, step by step

1. Mount the Payment Element in **deferred mode** before any booking exists:
   `stripe.elements({ mode: "payment", amount: <cents>, currency: "eur", paymentMethodTypes: ["card"] })`.
   Cards, Apple Pay and Google Pay all come in through `"card"`. The amount is the one the form shows for the
   chosen Deposit / Full price.
2. On "Pay": `await elements.submit()`. If it gives an error, show it and stop (nothing is booked yet).
3. Send `POST /api/public/requests` as today, with `"payment": "deposit" | "full"` and the `Idempotency-Key` header.
4. The answer is **201** (or **200** for a repeat with the same key: the same booking and the same `clientSecret`):

   ```json
   { "reference": "AW-2VCY2",
     "payment": { "clientSecret": "pi_..._secret_...", "amount": 109.00, "currency": "EUR",
                  "choice": "full", "expiresAt": "2026-12-22T12:05:00Z", "mode": "test" } }
   ```

   `checkoutUrl` is **gone** for the booking form (it is still there for the transfer form).
   If `payment.amount` is not the amount given in step 1, call `elements.update({ amount })` first.
5. `stripe.confirmPayment({ elements, clientSecret, redirect: "if_required",
   confirmParams: { return_url: "<form url>?paid=<reference>" } })`.
   - It gives an error (card declined, wrong code): show the message. The customer can try again (another card)
     with the **same** `clientSecret` until `expiresAt`. Do not send the request again.
   - No error: go to step 6.
   - 3-D Secure may leave for the bank and come back on `return_url` with `?paid=REF&payment_intent=...&redirect_status=...`.
     Then go to step 6.
6. Confirm with `GET /api/public/payments/status?reference=REF`. This endpoint already exists and returns no personal
   data: `{reference, status, paymentStatus}`. Poll every 2 s for up to about 30 s, because the webhook takes a moment.
   - `status` `CONFIRMED`: show "Booked".
   - Still `AWAITING_PAYMENT`: show "payment received, confirming…".
   - `CANCELLED`: the time to pay ran out.

Errors on POST are the same as today: `reasons.payment` = `not_available | full_not_allowed | invalid`, and
`502 payment_unavailable` (Stripe did not answer; the booking is cancelled and its seats are freed).

## 4. Server side

- POST makes the booking as today: `AWAITING_PAYMENT`, with seats held for `timeToPayMinutes`.
  It also makes one PaymentIntent:
  - the deposit or the total, in EUR, card only;
  - metadata `reference`, `bookingIds`, `choice`;
  - the receipt email is the customer's.
- The idempotency claims (V59) keep the `clientSecret`: a repeat never makes a second PaymentIntent.
- Webhook (`POST /api/public/payments/stripe/webhook`, signed, each event once):
  - `payment_intent.succeeded`: the payment is recorded, the amount paid is set, the booking is `CONFIRMED`, and
    the confirmation email goes out (the same as a paid Checkout today).
  - `payment_intent.payment_failed`: nothing changes. The booking keeps waiting so the customer can try another
    card. It is written in the audit log.
  - `payment_intent.canceled`: the booking is cancelled (`payment_cancelled`) and its seats are freed.
  - `charge.refunded`: the same as today (it works for both kinds).
- The time to pay runs out (the job runs every minute): the PaymentIntent is cancelled at Stripe and the booking is
  cancelled (`payment_expired`), the same as today. If it is paid after that, the booking stays cancelled and a
  "refund it in Stripe" warning goes in the audit log (the same as today).

## 5. What the owner must do in Stripe (test mode first)

1. **Webhook endpoint** `https://<backend>/api/public/payments/stripe/webhook`. Tick these events:
   - `payment_intent.succeeded`
   - `payment_intent.payment_failed`
   - `payment_intent.canceled`
   - keep the ones ticked today: `checkout.session.completed`, `checkout.session.async_payment_succeeded`,
     `checkout.session.async_payment_failed`, `checkout.session.expired`, `charge.refunded`
2. **Apple Pay**: Settings → Payment method domains → add `book.atlaswings.ma`. Google Pay needs nothing more
   (HTTPS only).
3. Put the publishable key in the server env `STRIPE_PUBLISHABLE_KEY`, use the test key first, and restart the backend.
