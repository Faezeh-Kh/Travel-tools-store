# Travel Tools Shop

A production-oriented travel/camping/outdoor store MVP for Persian-speaking customers, built as a maintainable Spring Boot learning and public portfolio project. See `PROJECT.md` for the domain contract and delivery phases, and `CLAUDE.md` for engineering conventions.

**Status:** Phases 1–7 (Foundation through Administration) are functionally complete.

- **Storefront and discovery:** home, catalog, product/category detail pages with a photo gallery and variant
  selection, site-wide header/footer, and a static contact page — Persian/RTL throughout, prices in Toman. The catalog
  supports search (from the site-wide header), category and in-stock filters, sorting, and pagination.
- **Cart:** an anonymous, cookie-identified cart with add/update/remove, server-calculated totals, and advisory stock
  checks. Concurrent mutations of the same cart are serialized with a pessimistic lock. The frontend shows a header
  badge, a cart page, and add-to-cart on product pages, kept in sync across browser tabs.
- **Checkout/orders:** placing an order from the cart with authoritative stock checks (locked variant rows), stock
  reduction, purchase-time item snapshots, `TT-` order numbers, and a confirmation lookup by a secret access token. The
  frontend has a checkout page (contact/delivery form with Persian validation next to an order summary) and an order
  confirmation page that can be printed or saved as PDF.
- **Development data:** a dev-only catalog seed generated from a product sheet (see below).
- **Admin access (Phase 7):** session-based admin login with CSRF protection, a one-time bootstrap of
  the first admin, admin account management, and password changes (see [Admin access](#admin-access)).

- **Catalog and order management (Phase 7):** admin APIs for categories, products, variants, stock, orders, and
  category/product images (see [Images](#images)).

There is no admin UI (planned as a separate frontend phase) and no online payment; order creation is kept separate
from payment for later. Hardening (Phase 8) is not started.

## Architecture and stack

Monorepo with two independently runnable applications:

- `backend` — Java 21, Spring Boot 4, Spring Web (MVC), Spring Security, Spring Data JPA, Bean Validation, Flyway,
  PostgreSQL, Maven.
- `frontend` — Next.js (App Router), React, strict TypeScript, Tailwind CSS.

Local infrastructure (PostgreSQL) runs via Docker Compose; both applications run directly on the developer machine.
To run everything in containers behind a reverse proxy, see [Production stack](#production-stack).

## Prerequisites

- Java 21
- Node.js 20+ and npm
- Docker (with Compose) for local PostgreSQL and for backend integration tests (Testcontainers)

## Configuration

The backend reads its configuration from environment variables, with local-friendly defaults matching Docker Compose
and the frontend dev server:

| Variable | Default | Purpose |
| --- | --- | --- |
| `DB_HOST` | `localhost` | PostgreSQL host |
| `DB_PORT` | `5432` | PostgreSQL port |
| `DB_NAME` | `travel_tools` | Database name |
| `DB_USER` | `travel_tools` | Database user |
| `DB_PASSWORD` | `travel_tools` | Database password |
| `FRONTEND_ORIGIN` | `http://localhost:3000` | The single origin allowed by CORS for `/api/**`. Credentialed requests (the cart and admin session cookies) require an explicit origin, not `*`. |
| `CART_COOKIE_SECURE` | `false` | Sets the `Secure` flag on the `cartId` cookie. Keep `false` for local HTTP; set `true` behind HTTPS. |
| `SESSION_COOKIE_SECURE` | `false` | Sets the `Secure` flag on the admin `JSESSIONID` and `XSRF-TOKEN` cookies. Keep `false` for local HTTP; set `true` behind HTTPS. |
| `MEDIA_DIR` | `./data/media` | Directory for uploaded images, relative to where the backend is started (git-ignored). The Docker image sets it to `/app/media`. The backend doesn't start if it can't write there. |
| `MEDIA_URL_PREFIX` | `/media` | What image URLs in API responses start with. The default is relative to the site's own origin; set a full address to serve images from a CDN. |
| `ADMIN_BOOTSTRAP_USERNAME`, `ADMIN_BOOTSTRAP_PASSWORD` | — | Create the first admin, once. Set both for the first start only, then remove them. See [Admin access](#admin-access). |

The frontend has its own variables (`API_BASE_URL`, `NEXT_PUBLIC_API_BASE_URL`); see `frontend/README.md`.

Copy `.env.example` to `.env` at the repository root and adjust values if needed; `.env` is used by Docker Compose and is git-ignored.

```bash
cp .env.example .env
```

## Local database (Docker Compose)

Starts a single PostgreSQL 18 container:

```bash
docker compose up -d
```

Stop it with `docker compose down` (add `-v` to also drop the data volume).

## Backend

```bash
cd backend
./mvnw spring-boot:run
```

Schema is managed exclusively by Flyway migrations under `src/main/resources/db/migration`.

### Admin access

Admins log in to the API with a server-side session. There is no admin UI yet; try the endpoints in Swagger UI, which
sends the CSRF header automatically.

**The first admin (one-time bootstrap).** Every admin endpoint requires a logged-in admin, so the first admin can't be
created through the API. Instead, start the backend once with both settings as environment variables (`.env` only
applies to Docker Compose):

```bash
ADMIN_BOOTSTRAP_USERNAME=your-name ADMIN_BOOTSTRAP_PASSWORD='a-long-temporary-password' ./mvnw spring-boot:run
```

On startup the backend creates that admin and records in the `admin_bootstrap` table that setup has happened. Then:

1. Log in and change the password (`PUT /api/admin/auth/password`).
2. Remove both settings from the environment. If they are left in place, they are ignored and a warning is logged.
3. Create further admins through `POST /api/admin/users`.

The bootstrap runs only once per database. Its marker, not the number of admins, decides: if every admin is later
disabled, a restart does not create a new one, even if the settings are still present. Before setup, invalid settings
(only one of the two, a username that breaks the rules, a password that is too short or too long) stop the application
from starting; after setup, any leftover settings are ignored with a warning. The password is never logged.

Rules: usernames are 3-50 characters of `a-z`, `0-9`, `.`, `_`, `-`, and are case-insensitive (stored lowercase).
Passwords are at least 12 characters and at most 72 bytes in UTF-8 (BCrypt's limit; 36 Persian letters), and not
whitespace only. Creating an admin requires the calling admin's own password as well, so an unlocked, logged-in browser
is not enough to add an account.

**Recovery** (direct database access, deliberately not automatic):

- All admins disabled: `UPDATE admin_users SET enabled = TRUE WHERE username = 'your-name';`
- No admin can log in at all: `DELETE FROM admin_bootstrap;`, then restart once with the bootstrap settings and a
  username that doesn't exist yet (an existing admin is never overwritten).

**Logging in from a client.** Browsers send cookies automatically, so every state-changing `/api/admin` request,
including login and logout, must also carry the CSRF token:

1. `GET /api/admin/auth/csrf` sets the `XSRF-TOKEN` cookie (readable by JavaScript).
2. Send its value in the `X-XSRF-TOKEN` header.
3. `POST /api/admin/auth/login` with a form-encoded (`application/x-www-form-urlencoded`) `username` and `password`.
   On success: `200 {username}`, an `HttpOnly`, `SameSite=Strict` `JSESSIONID` cookie, and a new `XSRF-TOKEN` cookie
   (the old token stops matching). The session id changes on login.
4. `POST /api/admin/auth/logout` ends the session (`204`) and clears the `XSRF-TOKEN` cookie; get a new one with step 1
   before logging in again.

Sessions expire after 30 minutes of inactivity and are held in memory, so a backend restart logs every admin out.
Disabling an admin ends their sessions; changing a password ends that admin's other sessions, and the session that
made the change stays logged in. Re-enabling an admin doesn't bring old sessions back. These take effect on each
session's next request (`401 SESSION_EXPIRED`): every admin's `credentials_version` increases on a password change or
a disable, each session remembers the version it logged in with, and every admin request compares the two in the
database. A request already in progress when the change commits is not cancelled. A rejected session can still fetch
a CSRF token, log out, and log in again. The storefront API is unaffected: it needs no session or CSRF token.

Not yet in place: limiting repeated failed logins (password guessing). It is planned for Phase 8 hardening; until
then, the 12-character minimum and BCrypt's cost are the only brakes.

### Images

Admins upload category and product images through the API (see the [endpoints](#api-documentation)).

- **Accepted:** JPEG, PNG, and WebP, at most 5 MB and 4096 x 4096 pixels. The format is recognized from the file's
  content, never from its name or declared type, and the whole image must decode. Animated WebP is not accepted.
- **Stored** unchanged in `MEDIA_DIR` under a new random name; the database keeps only that name. Files are never
  overwritten or deleted: past orders still show them.
- **Served** publicly at `/media/{file}`, cacheable for a year; only files with an image extension are. The frontend's origin passes `/media` on to the backend:
  Caddy in production, a Next.js rewrite in development.
- **Metadata stays in the file.** Photos from a phone can contain the place they were taken, and anyone can download
  them from the storefront. Export images for the web, without metadata, before uploading.

### Development catalog data

Local catalog data comes from the product sheet
`scripts/seed/products_seed.xlsx` and its CSV export `scripts/seed/products_seed.csv`. Run the backend with the `dev`
profile to load it:

```bash
./mvnw spring-boot:run -Dspring-boot.run.profiles=dev
```

Keep the profile on whenever you run the backend locally, not only for the first start: it also serves the catalog's
photos from `backend/dev-media` at `/media`. Without it, a seeded database still names those photos, but every one of
them returns 404. In IntelliJ IDEA, set **Active profiles** to `dev` in the run configuration (or the environment
variable `SPRING_PROFILES_ACTIVE=dev`). The seed then re-runs only when the SQL file has changed; when it does, it
overwrites local edits to the seeded products and variants (text, prices, stock, images).

The `dev` profile adds `src/main/resources/db/seed/R__dev_catalog_seed.sql` to the Flyway locations. It is a
repeatable migration: Flyway re-applies it whenever its content changes, and it upserts by product slug and variant
SKU, deactivating products and variants that are no longer in the sheet (including the V2 sample products). Without
the profile, no seed runs, so production and tests never see this data.

The SQL file is generated; regenerate it after changing the sheet instead of editing it by hand. From the repository
root, with Python 3 (standard library only):

```bash
python scripts/seed/generate_catalog_seed.py scripts/seed/products_seed.csv
python -m unittest discover scripts/seed   # generator tests
```

Sheet rules, which the script checks and reports by row number:

- Export the sheet as **CSV UTF-8**. Columns: `نام محصول`, `Slug`, `SKU`, `دسته‌بندی`, `توصیف کوتاه`, `مشخصات`,
  `قیمت واحد`, `تعداد موجودی`.
- Each row is one variant. Rows sharing a slug are one product and must share name, category, short description, and
  specification names. Specifications whose values differ between those rows become the variants' attributes.
- `مشخصات` format: `name: value; name: value1، value2;`. Multiple values are separated by `,` or `،`.
- Category must be one of the existing category names. Slugs are lowercase kebab-case and SKUs uppercase; treat both
  as permanent, because changing one creates a new product or variant and deactivates the old one.
- Product images live in `backend/dev-media/products/` (served at `/media` in the `dev` profile only), named after a variant's SKU: `<SKU>.webp` for one photo,
  `<SKU>.1.webp`, `<SKU>.2.webp`, ... for several (WebP, at most 1200px wide, to keep the repository and pages light). A product shows the photos of all its variants. The script lists
  image files that match no SKU.

### Backend tests

```bash
cd backend
./mvnw test
```

Integration tests boot the full Spring context against a real, ephemeral PostgreSQL container via Testcontainers (`@ServiceConnection`) — no H2 substitution. Docker must be running.

### Backend build

```bash
cd backend
./mvnw clean verify
```

## Frontend

See `frontend/README.md` for routes, project structure/conventions, and the frontend testing approach.

```bash
cd frontend
npm install
npm run dev
```

### Frontend tests

```bash
cd frontend
npm run test
```

Uses Vitest and React Testing Library.

### Frontend lint, type-check, and build

```bash
cd frontend
npm run lint
npx tsc --noEmit
npm run build
```

## Production stack

`docker-compose.prod.yml` runs the whole application in containers. It has not been deployed to a server yet: as
configured, it serves plain HTTP on the local machine only, so use it to check the production images and routing.

| Service | Role | Reachable from |
| --- | --- | --- |
| `caddy` | Reverse proxy and single entry point: `/api/*` goes to `backend`, `/media/*` goes to `backend`, everything else to `frontend` | `http://localhost` (port 80, bound to `127.0.0.1`) |
| `frontend` | Next.js standalone server | Inside the Compose network only |
| `backend` | Spring Boot API; applies Flyway migrations on startup; keeps uploaded images in a named volume (`media_data`) | Inside the Compose network only |
| `postgres` | PostgreSQL 18, with data in a named volume | Inside the Compose network only |

Start it from the repository root (`DB_PASSWORD` must be set, for example in `.env`, or Compose refuses to start):

```bash
docker compose -f docker-compose.prod.yml up -d --build
```

Stop it with `docker compose -f docker-compose.prod.yml down` (add `-v` to also drop the volumes:
the database, the uploaded images, and Caddy's data).
The stack has its own Compose project name, so it does not share containers or the database volume with the
development `docker-compose.yml`.

Behavior worth knowing:

- **One origin:** the browser reaches the frontend and the API through Caddy, so its API calls are relative
  (`/api/...`) and need no CORS. Server-side rendering calls the backend directly at `http://backend:8080`.
- **Build-time setting:** `NEXT_PUBLIC_API_BASE_URL` is compiled into the browser bundle, so it is a Docker build
  argument. Leave it empty for this stack; changing it requires rebuilding the frontend image.
- **Passed-through variables:** containers only receive the variables listed in the Compose file. Of the backend
  settings, that is the `DB_*` values (`DB_HOST`/`DB_PORT` are fixed to the `postgres` service),
  `SESSION_COOKIE_SECURE`, and the optional `ADMIN_BOOTSTRAP_*` values. Setting `CART_COOKIE_SECURE` in `.env` alone
  has no effect.
- **First admin:** set `ADMIN_BOOTSTRAP_USERNAME`/`ADMIN_BOOTSTRAP_PASSWORD` in `.env` for the first start, then remove
  them and recreate the backend container (see [Admin access](#admin-access)).
- **Catalog data:** the `dev` profile is not active, so the stack contains only what the versioned migrations create,
  including the V2 sample products, and not the development catalog seed.

Before running it on a real server:

- Replace `http://localhost` in `deploy/Caddyfile` with the domain so Caddy can obtain HTTPS certificates, and publish
  ports `80` and `443` publicly.
- Add `CART_COOKIE_SECURE: "true"` to the `backend` environment and set `SESSION_COOKIE_SECURE=true` in `.env`.
- Add a restart policy to the services.
- Schedule backups of the database **and** the `media_data` volume, together: the database refers to the image files by
  name. Back up the database first; since image files are never deleted, every name in it then has its file.
- Use a strong `DB_PASSWORD` before the first start. PostgreSQL only reads it when the data volume is first created.
- Deactivate the V2 sample products (`PATCH /api/admin/products/{id}`).

## API documentation

Published via springdoc-openapi while the backend is running:

- OpenAPI 3.1 document: `http://localhost:8080/v3/api-docs`
- Interactive Swagger UI: `http://localhost:8080/swagger-ui/index.html`

Endpoints implemented so far:

| Method | Path | Description |
| --- | --- | --- |
| GET | `/api/categories` | List active categories, ordered by name. Includes an optional `imageUrl`. |
| GET | `/api/products` | Paginated list of active products, each with a single price or a min/max range across its active variants. Query parameters below. |
| GET | `/api/products/{slug}` | Product detail: full description, images (`[{url, alt}]`, the main one first; `alt` may be null), specifications, category, and active purchasable variants. 404 if the slug is unknown or the product is inactive. |
| GET | `/api/cart` | The current cart (from the `cartId` cookie). Returns an empty cart when there is no cookie or the cart is unknown; never creates one. |
| POST | `/api/cart/items` | Add `{productVariantId, quantity}`. Creates the cart on first use and sets the `cartId` cookie. Adding an existing variant increases its quantity. |
| PATCH | `/api/cart/items/{itemId}` | Set an item's quantity: `{quantity}` (≥ 1). |
| DELETE | `/api/cart/items/{itemId}` | Remove an item. |
| POST | `/api/orders` | Place an order from the cart (`cartId` cookie) with the contact/delivery details below. 201 with the order and `Location: /api/orders/{accessToken}`. |
| GET | `/api/orders/{accessToken}` | The order behind a confirmation link. 404 for an unknown or malformed token. |
| GET | `/api/admin/auth/csrf` | Public. Sets the `XSRF-TOKEN` cookie (204). |
| POST | `/api/admin/auth/login` | Public. Form-encoded `username`, `password`. 200 `{username}`; 401 `AUTHENTICATION_FAILED`. |
| POST | `/api/admin/auth/logout` | Ends the session. 204. |
| GET | `/api/admin/auth/me` | Admin. The logged-in admin: `{username}`. |
| PUT | `/api/admin/auth/password` | Admin. `{currentPassword, newPassword}`. 204; 400 with a field error for a wrong current password, or a new password that breaks the rules or equals the current one. |
| GET | `/api/admin/users` | Admin. All admins, including disabled ones: `[{id, username, enabled, createdAt}]` (never a password or hash). |
| GET | `/api/admin/users/{id}` | Admin. One admin. 404 if unknown. |
| POST | `/api/admin/users` | Admin. `{username, password, currentPassword}`, where `currentPassword` is the calling admin's own. 201 with `Location`; 400 with a field error for a wrong `currentPassword`; 409 if the username is taken. New admins start enabled. |
| PATCH | `/api/admin/users/{id}` | Admin. `{enabled}`. 409 when disabling your own account or the last enabled admin. Admins are disabled, never deleted. |
| GET | `/api/admin/categories` | Admin. All categories, including inactive ones: `[{id, name, slug, description, imageUrl, active}]`, ordered by name. |
| GET | `/api/admin/categories/{id}` | Admin. One category. 404 if unknown. |
| POST | `/api/admin/categories` | Admin. `{name, slug, description}` (max 100 / 120 / 500 characters; the slug is lowercase letters and digits in words separated by single hyphens, e.g. `camping-lamps`). 201 with `Location`; 409 if the name or slug is taken. New categories start active, without an image. |
| PUT | `/api/admin/categories/{id}` | Admin. Replaces `{name, slug, description}`, same rules. Changing the slug breaks existing storefront links (`?category=<slug>`). The image and the active flag are not changed. |
| PATCH | `/api/admin/categories/{id}` | Admin. `{active}`. Deactivating hides the category from `GET /api/categories`; it is a 409 while any of its products is active. Categories are deactivated, never deleted. |
| PUT | `/api/admin/categories/{id}/image` | Admin. `multipart/form-data` with the image in `file`; sets or replaces the category's image and returns the category. See [Images](#images) for what is accepted: 413 `IMAGE_TOO_LARGE` over 5 MB, 415 `UNSUPPORTED_IMAGE_TYPE` for another format, 400 `INVALID_IMAGE` for an empty or damaged file or too many pixels. |
| DELETE | `/api/admin/categories/{id}/image` | Admin. Removes the category's image (no error if it has none) and returns the category. |
| GET | `/api/admin/products` | Admin. Paginated list of all products, active and inactive, ordered by name: `{items: [{id, name, slug, categoryId, categoryName, active, updatedAt}], page, size, totalElements, totalPages}`. Optional `categoryId`, `active`, `page` (default 0), `size` (default 20, max 100). |
| GET | `/api/admin/products/{id}` | Admin. One product with all fields, its category (`categoryId`, `categoryName`, `categoryActive`), and all of its variants, active and inactive. 404 if unknown. |
| POST | `/api/admin/products` | Admin. `{categoryId, name, slug, shortDescription, description, specifications}`. Limits: name 200, slug 220 (same format as category slugs), shortDescription 300, description 5000 characters; `specifications` is an optional object of up to 50 entries, keys up to 100 and values up to 500 characters, none blank; keys must not start or end with whitespace (values are trimmed). 201 with `Location`; 400 field error for an unknown `categoryId`; 409 if the slug is taken. New products start **inactive**, without images, and may be created in an inactive category. |
| PUT | `/api/admin/products/{id}` | Admin. Replaces those fields, same rules, including moving the product to another category. Moving an active product into an inactive category is a 409. Changing the slug breaks existing storefront links (`/products/<slug>`). The images and the active flag are not changed. |
| PATCH | `/api/admin/products/{id}` | Admin. `{active}`. Activating requires an active category (409 otherwise). A product may be active without an active variant; the storefront then lists it as unavailable. Products are deactivated, never deleted. |
| POST | `/api/admin/products/{productId}/images` | Admin. `multipart/form-data` with the image in `file` and an optional `alt` text (max 250 characters); adds it after the other images. 201 with the product's images: `[{file, url, alt}]`, the main one first (the same for the two endpoints below). 409 when the product already has 8 images; otherwise the same errors as for category images. |
| PUT | `/api/admin/products/{productId}/images` | Admin. `{images: [{file, alt}]}`: sets the order and alt texts. Must list exactly the product's current images, each once, or it is a 409 (one was added or removed meanwhile). The first becomes the main image. |
| DELETE | `/api/admin/products/{productId}/images/{file}` | Admin. Removes one image from the product. 404 if the product doesn't have it. Orders placed earlier keep showing it. |
| GET | `/api/admin/products/{productId}/variants/{variantId}` | Admin. One variant: `{id, sku, attributes, price, stockQuantity, active}`. 404 if unknown or it belongs to another product (the same for the endpoints below). A product's variants are listed by `GET /api/admin/products/{id}`. |
| POST | `/api/admin/products/{productId}/variants` | Admin. `{sku, attributes, price, stockQuantity}`. SKU: max 64 characters, uppercase letters and digits in words separated by single hyphens (e.g. `TENT-3P-GRN`; trimmed and uppercased), unique across all products. `attributes`: optional, up to 20 entries with the same rules as product specifications, and at most 500 characters together as "name: value" pairs (an order stores them as one text). `price`: above 0, at most 99,999,999.99 with 2 decimals. `stockQuantity`: 0 or more. 201 with `Location`; 409 for a taken SKU or the same attributes as another variant of the product (inactive ones included). New variants start active. |
| PUT | `/api/admin/products/{productId}/variants/{variantId}` | Admin. Replaces `{sku, attributes, price}`, same rules. Carts show the new price; orders keep the price they were placed at. Stock and status are not changed. |
| PUT | `/api/admin/products/{productId}/variants/{variantId}/stock` | Admin. `{expectedStockQuantity, stockQuantity}`: the counted stock replaces the stored value only if that still equals `expectedStockQuantity`, the value the admin saw; otherwise a sale or another admin changed it meanwhile, and it is a 409 that changes nothing. Stock means *available to sell*: checkout reduces it when an order is placed, so units of orders not yet shipped are still on the shelf but no longer in stock. |
| PATCH | `/api/admin/products/{productId}/variants/{variantId}` | Admin. `{active}`. Deactivating a product's last active variant leaves the product listed as unavailable. Variants are deactivated, never deleted. |
| GET | `/api/admin/orders` | Admin. Paginated list, newest first: `{items: [{id, orderNumber, status, firstName, lastName, city, totalPrice, itemCount, createdAt}], page, size, totalElements, totalPages}`. Optional `status`, `orderNumber` (exact, case-insensitive), `page` (default 0), `size` (default 20, max 100). |
| GET | `/api/admin/orders/{id}` | Admin. One order with contact details, address, notes, and its items (the purchase-time snapshot plus `productId`/`productVariantId`). 404 if unknown. |
| PATCH | `/api/admin/orders/{id}` | Admin. `{status}`, by name (enum values in request bodies are always names; a number such as `1` is a 400). Allowed: `PENDING` → `CONFIRMED` or `CANCELLED`; `CONFIRMED` → `SHIPPED` or `CANCELLED`; `SHIPPED` → `DELIVERED`. Anything else, including the current status, is a 409. Cancelling returns every item's quantity to its variant's stock (also for a variant deactivated since). Orders are never deleted. |

"Admin" endpoints require a logged-in admin session (401 otherwise) and, for every method other than `GET`, the CSRF
header (403 `CSRF_INVALID` otherwise).

`GET /api/products` query parameters (all optional):

| Parameter | Default | Description |
| --- | --- | --- |
| `search` | — | Case-insensitive partial match on name or description (max 200 characters). |
| `category` | — | Category slug. |
| `inStock` | `false` | When `true`, only products with an active variant in stock. |
| `sort` | name | `newest`, `price-asc`, or `price-desc`. Without it, products are ordered by name; ties are always broken by name. |
| `page` | `0` | Zero-based page index. |
| `size` | `20` | Page size, 1–100. |

The response is `{items, page, size, totalElements, totalPages}`.

**Cart contract.** The cart is anonymous and identified by an HTTP-only, `SameSite=Lax` `cartId` cookie (30 days),
refreshed on every mutation. All cart endpoints return the full cart (`{id, items, subtotal, totalPrice}`). Prices and
totals are always calculated on the server from current variant prices and never taken from the client. Requests for
an unknown, inactive, or not-owned variant, cart, or item return 404. A quantity above the variant's current stock
returns 409. This stock check is advisory feedback, not a reservation: checkout re-validates stock when it creates the
order (see the order contract below).

**Order contract.** `POST /api/orders` takes `{firstName, lastName, phoneNumber, address, city, postalCode, notes}`:

| Field | Rule |
| --- | --- |
| `firstName`, `lastName` | Required, max 100 characters, letters only (see below). |
| `phoneNumber` | Required Iranian mobile number: `09` followed by 9 digits. |
| `address` | Required, max 500 characters. |
| `city` | Required, max 100 characters, letters only (see below). Not checked against a list of cities. |
| `postalCode` | Required, 10 digits. |
| `notes` | Optional, max 1000 characters. |

"Letters only" means letters of any script (Persian or English), combining marks, spaces, and the zero-width
non-joiner (U+200C) used inside Persian words; digits and punctuation are rejected. Surrounding whitespace is
removed, and `phoneNumber`/`postalCode` also accept Persian or Arabic digits with spaces or
hyphens between digit groups (normalized before validation). Checkout locks the cart and its variant rows, re-checks
availability and stock, reduces stock, snapshots each item at its current price, and empties the cart (the cart and
its cookie remain for the next purchase), all in one transaction. 404 when there is no cart; 409 (`CONFLICT`) when the
cart is empty or an item is unavailable or short of stock - nothing is changed then. A repeated submit of the same
cart finds it empty, so it can't create a second order.

An order has two identifiers: the human-readable `orderNumber` (`TT-100001`, sequential, for display and support) and
a random `accessToken`. Only the token can read an order's details (name, phone, address), because sequential numbers
are guessable; the response that places the order is the only place the token is handed out. Order responses are sent
with `Cache-Control: no-store`.

Errors use a consistent JSON shape (`{timestamp, status, code, message, fieldErrors}`) for both application errors and
framework-level ones (unmapped routes, wrong HTTP methods, malformed requests), via a global exception handler that hides
internal exception/database details. Codes: `NOT_FOUND` (404), `CONFLICT` (409, also when a database uniqueness rule rejects a
concurrent duplicate), `VALIDATION_ERROR` (400, with `fieldErrors`), `REQUEST_ERROR` (other framework-level errors,
e.g. unmapped routes or unsupported methods), and `INTERNAL_ERROR` (500). Image uploads add `IMAGE_TOO_LARGE` (413),
`UNSUPPORTED_IMAGE_TYPE` (415), and `INVALID_IMAGE` (400). The admin API adds `UNAUTHORIZED` (401, not
logged in), `AUTHENTICATION_FAILED` (401, wrong credentials or a disabled account, deliberately indistinguishable),
`SESSION_EXPIRED` (401, the session was ended by disabling the admin or by a password change), `CSRF_INVALID` (403),
and `FORBIDDEN` (403).
