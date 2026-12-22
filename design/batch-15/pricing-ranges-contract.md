# Batch 15: price ranges (owner, 2026-12-22)

## 1. By seat: one rule only

- `people.seatRule` is always `ALL_SEATS`: the range that holds the seat count prices **every** seat.
- "Step by step" (`STEPPED`) is removed.
  - Flyway **V61** turns every `STEPPED` option into `ALL_SEATS`. The ranges stay as they are.
  - Old bookings keep their stored price lines.
- API on save (PUT/POST product):
  - `seatRule` `ALL_SEATS`, or left out: saved as `ALL_SEATS`.
  - `seatRule` `STEPPED`: **400** `options[i].people.seatRule: STEPPED was removed (ALL_SEATS only)`.
  - We reject it rather than ignore it, so a product is never saved with a price the owner did not see.
- Responses still send `seatRule: "ALL_SEATS"` for bySeat options.

## 2. By travelers: price ranges by group size

Owner example: "2 tickets at 100 each, but from 3 tickets each one is 90".

`options[i].people` (mode `travelers`) gets an optional `priceRanges`:

```json
"people": { "mode": "travelers", "types": [], "vehicles": [],
            "priceRanges": [ {"from": 1, "to": 2,  "price": 100, "oldPrice": null},
                             {"from": 3, "to": 10, "price": 90,  "oldPrice": 110} ] }
```

- Rules (the same as the by-seat ranges):
  - 1 to 10 ranges.
  - The first `from` is 1, and each next `from` is the previous `to` + 1 (no gaps, no overlaps).
  - Each `to` is at least its `from`.
  - The last `to` is at most the option's max people.
  - Prices are 0 or more; `oldPrice`, when given, is higher than the price.
  - Errors look like `options[0].people.priceRanges[1].from: must be 3 (no gaps or overlaps)`.
- Left out, `[]` or `null`: no ranges, so the option keeps today's single price (`prices[traveler]`).
- With ranges, the server sets `prices` to `[{"peopleType":"traveler","price":<cheapest range price>,"oldPrice":<its oldPrice>}]`, so "from" prices and lists keep working. A sent `prices` is ignored. With no ranges, `prices` is required as today.
- `priceRanges` is only kept for mode `travelers`; it is dropped for the other modes.

### The price of a booking

- The range that holds the **total ticket count** prices **all** the tickets (the same "all at one price" rule as by seat).
- Example: 4 travelers with the ranges above gives 4 × 90 = 360.
- Booking price line: `{code: "traveler", label: "Traveler", count: 4, basePrice: 90.00, unitPrice: 90.00, amount: 360.00}`. The UI shows it as "Travelers × 4 (€90 each)".
- More tickets than the last `to`:
  - back office: 400 `people: 12 travelers is more than the last price range (10)`;
  - public form: `reasons.tickets = "over_max"`.
- As today, the price is a snapshot: it is only calculated again when the trip changes.

### Day prices (calendar and Module 5 rules)

A day's price change is relative: a percent or an amount, up or down. It applies to the range's price, the same way it applies to the single price today and to the by-seat ranges. Nothing new is stored per day.

Example: +10 % on Saturday gives 110 for 1–2 tickets and 99 from 3 tickets.

## 3. Public form

- `GET /api/public/form`: `product.options[i].people.priceRanges` (`[{from, to, price, oldPrice}]`), only when the option has ranges.
- `GET /api/public/availability`: `prices[optionId]` keeps `"traveler"` (the cheapest range's day price) and adds one key per range, `"traveler:<from>"`, with that range's day price. By-seat already uses `"<vehicleClassId>:<from>"`.
- What the form shows must match the server:
  - unit = `prices[optionId]["traveler:<from of the range holding N>"]`;
  - total = unit × N.
