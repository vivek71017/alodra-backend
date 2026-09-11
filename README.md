# Alodra Backend

Products, cart, auth (with OTP email verification), orders, payments (Razorpay), wishlist,
reviews, coupons, addresses, and admin management (products, categories, orders, customers,
banners, settings). Every module listed below has a real, working implementation, not a stub.

**Payments: Razorpay only.** Stripe support existed earlier in this project's history and
was removed by business decision — a single gateway is simpler to operate, reconcile, and
reason about the security surface of than two.

## Stack
Java 21 · Spring Boot 3.3 · Spring Security (JWT, stateless) · Spring Data JPA
· PostgreSQL · Redis · Maven

## What's implemented
- `GET /api/v1/products` — paginated list, filter by `category` (a slug, e.g. `facewash`), search by `q`
- `GET /api/v1/products/{slug}` — product detail
- `POST /api/v1/products` / `PUT /api/v1/products/{id}` — admin-only writes (`@PreAuthorize("hasRole('ADMIN')")`)
- `GET /api/v1/cart` — get-or-create the current cart
- `POST /api/v1/cart/items` — add item (validates stock)
- `PATCH /api/v1/cart/items/{productId}` — change quantity (0 removes it)
- `DELETE /api/v1/cart/items/{productId}` — remove item
- **Auth module**:
  - `POST /api/v1/auth/register` — email + password (min 10 chars); creates an **unverified**
    account and emails a 6-digit OTP (stubbed to a log line — see `EmailService`). Does
    *not* log the user in yet.
  - `POST /api/v1/auth/verify-email` — `{email, otp}`; correct code activates the account
    and logs them in (returns tokens same as `/login`). 5 wrong attempts or a 10-minute
    expiry invalidates the code — call `resend-otp` for a new one.
  - `POST /api/v1/auth/resend-otp` — same response whether or not the email exists/is
    already verified, to avoid leaking either fact.
  - `POST /api/v1/auth/login` — rejects unverified accounts with a clear message; 5 failed
    password attempts locks the account for 15 minutes
  - `POST /api/v1/auth/change-password` (auth required) — for a logged-in user changing
    their password by choice, distinct from the forgot/reset flow below
  - `POST /api/v1/auth/refresh` — rotates the refresh token (old one is burned on use)
  - `POST /api/v1/auth/logout` — revokes the refresh token, clears the cookie
  - `POST /api/v1/auth/forgot-password` / `reset-password` — token emailed (stubbed to a log line)
  - **Rate limiting**: all `/api/v1/auth/**` endpoints (plus `/contact` and `/orders/track`)
    are capped at 15 requests / 5 minutes per IP, backed by Redis (`RateLimitFilter`) so the
    limit holds across multiple backend instances, not just per-process. Fails open (allows
    the request) if Redis is unreachable, logging a warning — an outage there shouldn't be
    able to lock everyone out of logging in.
  - Access tokens are short-lived JWTs (15 min) returned in the JSON body; refresh tokens
    are opaque, stored server-side as a SHA-256 hash only, and delivered as an httpOnly,
    `SameSite=Strict` cookie scoped to `/api/v1/auth` — never put the refresh token where
    frontend JS can read it
  - One admin account can be seeded on first boot via `ADMIN_EMAIL` / `ADMIN_PASSWORD` env vars (`AdminSeeder`, pre-verified) — leave them blank to skip
- **Orders module**:
  - `POST /api/v1/orders/checkout` — converts the caller's cart into an order (auth required). Re-validates stock and re-prices every line at the *current* product price, not the cart's older snapshot; deducts stock immediately; clears the cart; order starts as `PENDING_PAYMENT`
  - **Shipping**: flat ₹50, free above ₹499 subtotal (pre-discount) — read from
    `/api/v1/admin/settings/shipping` at checkout time (`OrderService.computeShippingFee`),
    so an admin can change either number without a deploy. `order.total` = subtotal −
    discount + shipping; that's what actually gets charged.
  - **Tax**: GST is treated as already included in each product's listed price (no separate
    tax line added at checkout) — see `tax.inclusive_pricing` in admin settings, defaulted
    to `true`. If you'd rather show tax as a separate line, that's a checkout-math change,
    not just a settings flip.
  - `GET /api/v1/orders` / `GET /api/v1/orders/{id}` — the caller's own order history/detail (ownership-checked — you can't fetch someone else's order by guessing an id)
  - `POST /api/v1/orders/track` (public, no login) — verified by phone number instead
  - `GET /api/v1/orders/{id}/invoice` — PDF invoice, only for orders past `PENDING_PAYMENT`
  - `GET /api/v1/admin/orders` (admin) — all orders, optional `?status=` filter
  - `PATCH /api/v1/admin/orders/{id}/status` (admin) — moves an order through a real state
    machine (e.g. `DELIVERED` can only go to `REFUNDED`, not back to `PENDING_PAYMENT`);
    cancelling/refunding automatically restocks the items
  - A scheduled job (`OrderService.cancelAbandonedOrders`, every 5 min) cancels and
    restocks any order still `PENDING_PAYMENT` after 30 minutes — otherwise stock held for
    an abandoned checkout would never come back
- **Payments module (Razorpay)**:
  - `POST /api/v1/orders/{id}/razorpay-order` (auth, order owner) — creates (or reuses) a
    Razorpay order, amount always in INR paise, returns what the frontend's Razorpay
    Checkout widget needs (`razorpayOrderId`, `razorpayKeyId`, `amountPaise`)
  - `POST /api/v1/payments/razorpay/webhook` (public, signature-verified via
    `X-Razorpay-Signature` + `RAZORPAY_WEBHOOK_SECRET`, not a JWT) — on `payment.captured`,
    flips the matching order to `PAID` and emails an order confirmation; idempotent, so a
    duplicate webhook delivery is a safe no-op
  - Needs `RAZORPAY_KEY_ID`/`RAZORPAY_KEY_SECRET`/`RAZORPAY_WEBHOOK_SECRET` set (get all
    three from the Razorpay dashboard, test mode to start); everything else in the app runs
    fine without them, only the payment endpoints will error until they're set
  - Implemented via direct calls to Razorpay's REST API (`RazorpayConfig` + `RestClient`)
    rather than their Java SDK — the REST contract is stable and documented, whereas I
    couldn't verify the exact SDK method signatures without network access in the
    environment that wrote this. If you'd rather use the official SDK, `PaymentService`'s
    Razorpay methods are the only things that would need to change.
  - Needs `RAZORPAY_KEY_ID`, `RAZORPAY_KEY_SECRET`, `RAZORPAY_WEBHOOK_SECRET` from the
    Razorpay dashboard; everything else runs without them
- **Wishlist module**:
  - `GET /api/v1/wishlist` / `POST /api/v1/wishlist/{productId}` / `DELETE /api/v1/wishlist/{productId}`
  - Auth required for all three; adding the same product twice is a no-op, not an error
- **Admin product management** (was previously write-only):
  - `GET /api/v1/products/admin/all` (admin) — lists every product including inactive ones
    (the public `/products` list only shows active products)
  - `DELETE /api/v1/products/{id}` (admin) — soft-delete (sets `active=false`); this used to
    be an unimplemented placeholder, now actually works
  - `POST /api/v1/products/{id}/reactivate` (admin) — undoes the above
- **Real email delivery** (`EmailService`): sends real HTML emails over SMTP — works with
  SES, SendGrid, Mailgun, or Gmail SMTP (with an app password) for testing. Set `MAIL_HOST`
  / `MAIL_USERNAME` / `MAIL_PASSWORD` / `MAIL_FROM`; leave `MAIL_HOST` blank and it falls
  back to logging instead of failing, same graceful-degradation pattern as Razorpay/admin-seed.
- Stateless JWT auth filter (`JwtAuthFilter`) + guest carts via an `X-Guest-Session-Id` header
- Global exception handler with a consistent error shape and no leaked internals
- Security headers (CSP, HSTS, frame-deny), CORS locked to an allow-list, BCrypt password hashing (cost 12)

### Trying login end-to-end
```bash
# Register — creates an unverified account, "sends" an OTP (check the backend logs for it,
# since email delivery is stubbed)
curl -i -X POST http://localhost:8080/api/v1/auth/register \
  -H "Content-Type: application/json" \
  -d '{"email":"jane@example.com","password":"correct-horse-battery"}'
# -> look at the docker compose logs for a line like: [stub email] OTP for jane@example.com — code: 482913

# Verify with that code — this is what actually logs you in
curl -i -X POST http://localhost:8080/api/v1/auth/verify-email \
  -H "Content-Type: application/json" \
  -d '{"email":"jane@example.com","otp":"482913"}'
# -> 200, JSON body has accessToken; response also sets a refresh_token cookie

# Or use the seeded admin (pre-verified, no OTP needed) from ADMIN_EMAIL/ADMIN_PASSWORD
curl -i -X POST http://localhost:8080/api/v1/auth/login \
  -H "Content-Type: application/json" \
  -d '{"email":"admin@alodra.test","password":"ChangeThisPassword123"}'

# Use the access token
curl http://localhost:8080/api/v1/cart \
  -H "Authorization: Bearer <accessToken>"

# Admin-only write — will 403 unless the token's role is ADMIN
curl -i -X POST http://localhost:8080/api/v1/products \
  -H "Authorization: Bearer <adminAccessToken>" -H "Content-Type: application/json" \
  -d '{"name":"Test","category":"LOTION","price":100,"stockQuantity":10}'

# Add something to the cart, then checkout
curl -X POST http://localhost:8080/api/v1/cart/items \
  -H "Authorization: Bearer <accessToken>" -H "Content-Type: application/json" \
  -d '{"productId":"<a product id from GET /api/v1/products>","quantity":2}'

curl -i -X POST http://localhost:8080/api/v1/orders/checkout \
  -H "Authorization: Bearer <accessToken>" -H "Content-Type: application/json" \
  -d '{"shippingAddress":{"recipientName":"Jane Doe","phone":"9999999999","line1":"221B Baker St","city":"Mumbai","state":"MH","postalCode":"400001","country":"IN"}}'
# -> 201, order created as PENDING_PAYMENT, cart is now empty, product stock decremented

# Save something to the wishlist
curl -i -X POST http://localhost:8080/api/v1/wishlist/<a product id> \
  -H "Authorization: Bearer <accessToken>"
curl http://localhost:8080/api/v1/wishlist -H "Authorization: Bearer <accessToken>"
```

## What's intentionally out of scope
Reviews/ratings moderation UI on the admin side, sales analytics/reports, audit logging
(no record yet of which admin changed what, when), a formal security audit/pentest (this
has been built carefully but never independently tested), and CI/CD. Tax is treated as
already included in product prices (no separate tax-calculation logic); shipping is a flat
rate with a free-shipping threshold, both admin-editable and actually read at checkout —
see the Checkout section above.

## Running locally
```bash
cp .env.example .env    # fill in DB_PASSWORD and JWT_SECRET
docker compose up --build
```
The API comes up on `http://localhost:8080`. Point the `alodra-frontend` project's
`VITE_API_URL` at that address (see its own README for setup).

## Running tests
Requires Maven installed locally (`mvn -v` to check), or run it through your IDE (IntelliJ
bundles its own Maven runtime, so opening the project there works without installing
anything extra):
```bash
mvn test
```
There's no Maven Wrapper (`mvnw`) in this project — the Docker build uses the official
`maven:3.9.9-eclipse-temurin-21` image instead, which needs no wrapper. If you'd prefer
`./mvnw` for local CLI use, generate one with `mvn -N wrapper:wrapper` (requires Maven
installed once to bootstrap it).

**`FullUserJourneyIntegrationTest` requires Docker running locally.** Every other test
class mocks the repository layer (fast, no external dependencies); this one uses
Testcontainers to spin up real Postgres and Redis containers and runs the actual register
→ OTP-verify → login → cart → checkout flow through real HTTP calls (MockMvc) against a
real database — including the full Flyway migration chain (V1...V13), which is exactly
the kind of thing a mocked test can't catch if a migration were ever broken. If Docker
isn't running, this one test class will fail to start its containers while everything
else still passes — that's expected, not a sign the rest of the suite is broken.

## Notes on `ddl-auto: validate`
The config assumes a migration tool (Flyway/Liquibase) owns the schema in any
real environment — `validate` intentionally will not create tables for you.
Add a `V1__init.sql` migration mirroring the `Product`/`Cart`/`CartItem`
entities before first run, or switch to `ddl-auto: update` for local
experimentation only (never in production).
