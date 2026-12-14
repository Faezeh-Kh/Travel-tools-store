# Travel Tools Shop

A production-oriented travel/camping/outdoor store MVP for Persian-speaking customers, built as a maintainable Spring
Boot learning and public portfolio project. Prioritize mobile usability, discovery, and simple checkout. CLAUDE.md
defines engineering and verification rules.

## Stack and architecture

- Backend: Java 21, Spring Boot/Web/Data JPA/Security, Jakarta Bean Validation, PostgreSQL, Flyway, Maven,
  OpenAPI/Swagger.
- Tests: JUnit 5, Mockito, Spring Boot Test, PostgreSQL Testcontainers; Vitest and React Testing Library for frontend
  tests.
- Frontend: Next.js, React, strict TypeScript, Tailwind CSS. Select stable compatible versions.
- Modular monolith, package-by-feature. Separate API, application, domain, and persistence responsibilities without
  mandatory sublayers or empty scaffolding; preserve useful domain boundaries for future expansion.
- Docker Compose initially runs PostgreSQL only; backend and frontend run directly on the developer machine during
  normal development. Defer deployment infrastructure until needed. Uploaded images are files in one directory (a
  Docker volume in production) that the backend serves itself; no object storage or CDN until there is a need.
- Use a single monorepo with `backend/` and `frontend/` as top-level directories. Both applications must remain
  independently runnable and buildable.

## Domain contract

| Model          | Fields                                                                                                                                          |
|----------------|-------------------------------------------------------------------------------------------------------------------------------------------------|
| Product        | id, name, slug, shortDescription, description, category, images, specifications, active, createdAt, updatedAt                                   |
| ProductVariant | id, product, sku, attributes (e.g. color/size/capacity), price, stockQuantity, active, createdAt, updatedAt                                     |
| Category       | id, name, slug, description, image (optional), active                                                                                           |
| Cart           | id, items, createdAt, updatedAt; calculated subtotal, totalPrice                                                                                |
| CartItem       | id, cart, productVariant, quantity; calculated unitPrice, totalPrice                                                                            |
| Order          | id, orderNumber, status, items, firstName, lastName, phoneNumber, address, city, postalCode, notes (optional), totalPrice, createdAt, updatedAt |
| OrderItem      | id, order, productId, productVariantId, productName, variantDescription, productImage (optional), sku, quantity, unitPrice, totalPrice         |

These are domain attributes, not a mandatory database-column layout. Each Cart owns its CartItems; each Order owns its
OrderItems. Cart prices/totals are calculated from current variant prices, not stored as authoritative values. OrderItem
descriptive and monetary fields are purchase-time snapshots; Order stores the submitted contact/delivery details and
purchase total. Address fields may be grouped into a value object. Select anonymous cart identification and storage
during the cart phase; no customer account is required.

Price and stock belong exclusively to variants. Products without options have one default variant; purchasing requires
an active variant available for sale. Product/category slugs and variant SKUs are unique. Money uses decimal values;
all amounts are in Toman (تومان), stored and displayed without conversion.

Categories are database-managed. Initial categories: Camping & Shelter, Camping Furniture, Cooking & Food, Lighting &
Power, Travel Accessories.

## Shopping flow

**Catalog:** Show active products once each, with a common variant price or minimum/range. Details allow selection of
active purchasable variants. Search names/descriptions using PostgreSQL case-insensitive partial matching; filter by
category/in-stock; sort by price ascending/descending or newest; paginate.

**Cart:** Add/remove variants, change quantities, show subtotal/total. Server validates existence, product/variant
availability, quantity, and stock; calculates totals from current authoritative prices, never client prices. This
stock/availability check is advisory (feedback while shopping), not a reservation or guarantee — concurrent cart
mutations against the same cart are serialized via a cart-level pessimistic lock (see `CartService`), so quantities
can't be silently lost to a race, but cart-time stock can still drift before checkout.

**Checkout:** Collect first/last name, phone, address, city, postal code, optional notes. Must re-validate stock and
variant/product availability authoritatively — inside its own transaction, at order-creation time — regardless of what
the cart shows; the cart's own stock check is advisory only. Keep order creation decoupled for future payments; build
no payment-provider infrastructure now.

Checkout locks the cart, then the cart's variant rows sorted by id (see `OrderService`), and reduces stock when the
order is created, so stock is already committed to PENDING orders. Consequence for Phase 7: cancelling an order must
return its quantities to stock (`AdminOrderService` does). Items are priced at checkout time; if a price changes between viewing the cart and
submitting, the order uses the new price (shown on the confirmation). Known limitation, accepted while there is no
payment step: a guard would have the client send the total it displayed and reject a mismatch.

Deactivating a product (`AdminProductService`) first locks that product's variant rows (sorted by id), then the
product. Checkout, after its variant locks, takes a shared lock (FOR SHARE) on their products: checkouts don't block
each other, but a checkout and a product status change wait for each other, so a checkout never sells based on a
product status that a deactivation is about to change - also for a variant created after the deactivation locked
the product's existing variants.

A category can only be deactivated while none of its products is active (`AdminCategoryService`), so no product on
sale sits in a hidden category; the storefront, cart, and checkout therefore don't check the category's status. The
deactivation locks the category row before checking. Activating a product, or moving an active product into another
category, locks that category row first and rejects an inactive category, so one of the two always sees the other.
New products start inactive and may be prepared in an inactive category. An active product may have no active
variant: the storefront lists it as unavailable, so neither activating a product nor deactivating its last variant
checks the other.

**Images** (`ImageStorage`, `AdminProductImageService`): a category has at most one image, a product at most 8 in a
fixed order with optional alt texts; the first is the main one. The database (order snapshots included) stores file
names, never URLs; `MediaUrls` adds the configurable prefix, so moving the files is a configuration change.
- Files are immutable: every upload gets a new random name, and no file is overwritten or, once its transaction
  committed, deleted - removing or replacing an image keeps its file because orders may show it. A rollback deletes
  the file just written; if a commit's outcome is unknown, the file is kept.
- Uploads are checked (size, format, dimensions, full decode) but stored unchanged. Re-encoding would drop the
  orientation tag and color profile (rotated photos, shifted colors), degrade JPEGs, and can't write WebP with Java.
  Accepted consequence: metadata such as a photo's GPS position stays in the public file.
- Image changes take the same category or product lock as every other change, after the upload has been checked.

**Admin locks:** every admin change of a category, product, or variant locks the row it changes - Hibernate's UPDATE
writes every column, so an unlocked change could write back fields another one changed meanwhile (for a variant, the
stock a checkout just reduced). Locks are always taken in the order cart -> category -> variants (sorted by id) ->
product, which no operation reverses, so they can't deadlock: checkout takes cart -> variants -> products (shared);
product deactivation variants -> product; product activation and moves category -> product; an order status change
order -> its variants (sorted by id; a cancel returns the units under those locks, and the order lock makes a second
cancel find the order already cancelled). Variant changes lock that variant, then the
product if they need it, never further variants; creating a variant locks its product, so it waits for a running
product deactivation. Stock is set to the counted value under the variant lock, but only if it still equals the
value the admin saw (`expectedStockQuantity`); a sale or another admin's change in between makes the count outdated,
and the update is rejected (409) instead of silently replacing the newer value. Stock means available to sell, not
the physical count: checkout reduces it when an order is placed, so units of orders not yet shipped are still on the
shelf but no longer in stock.

Variants (`AdminVariantService`) start active. Their price is above zero. No two variants of a product have the same
attributes (inactive ones included), checked under the product lock. Their attributes, as "name: value" text, fit an
order's variant description (500 characters), so checkout can always store them. Checkout rejects an order whose
total exceeds its NUMERIC(12, 2) columns with a 409, since a cart line's quantity is limited only by stock.

Known limitation, accepted for the MVP: the locks serialize concurrent requests, but an edit (PUT) sent from a form
loaded long ago still overwrites changes committed since then (last write wins). The damage is limited to the fields
each PUT replaces - a product's descriptive fields, a variant's SKU, attributes, and price - because status, images,
and stock have their own endpoints. A version column that the admin UI sends back with each edit would turn this
into a 409; add it together with the admin UI.

**Orders:** Assign unique human-readable numbers. Order numbers are sequential and therefore guessable, so an
order's details are only readable through a separate random access token (the customer's confirmation link). Snapshot productId, productVariantId, productName, variantDescription,
sku, quantity, unitPrice, totalPrice, and the product's primary image; subsequent catalog changes cannot alter
purchases. Statuses: PENDING, CONFIRMED, SHIPPED, DELIVERED, CANCELLED. Admins move orders PENDING -> CONFIRMED or CANCELLED,
CONFIRMED -> SHIPPED or CANCELLED, SHIPPED -> DELIVERED; DELIVERED and CANCELLED are final (`OrderStatus`). An order
can't be cancelled once shipped: that would be a return, which is out of scope. Repeating the current status is
rejected like any other disallowed change. Competing changes are serialized by the order lock, and the transition
rules reject the later one where it conflicts (e.g. shipping vs. cancelling), so the request carries no expected
current status. Only `updated_at` records the last change; a status history (who changed it, a cancellation reason)
is deferred until the admin UI needs it.

**Administration:** Authenticated, authorized admins create/edit/deactivate products, variants, and categories; update
variant prices/stock; view orders and change status. Customer browsing is anonymous; defer registration while allowing
future accounts.

**Retention:** Orders are never deleted; an order that will not proceed is CANCELLED. Products and variants referenced
by orders or carts, and categories that have products, are deactivated, never physically deleted (foreign keys reject
such deletes). Retained rows cost little storage at this catalog size. Decision point for Phase 8: if abandoned carts or
inactive catalog rows accumulate, add a scheduled cleanup that deletes carts older than an agreed age, then inactive
products/variants no longer referenced; orders are never purged. Such a job must take each cart's lock before deleting
its items, as cart edits and checkout do; checkout relies on a locked cart's items not changing underneath it.

## Storefront and documentation

Entire customer UI: Persian, correctly formatted, RTL, mobile-first through desktop. Public product/category pages use
descriptive slug URLs, titles, meta descriptions, and useful structured metadata. Choose appropriate Next.js server
rendering/static generation/caching; client components only where interactivity requires them, without forced dynamic
SSR.

Publish OpenAPI contracts including validation/authentication. Maintain README with overview, architecture/stack,
prerequisites, configuration, local database/Docker setup, application startup, tests, and API documentation.

Frontend code organizes by usage scope: components shared across multiple pages live directly under
`frontend/src/components/`; components used by exactly one area live in a matching subfolder (`layout/` for the
site-wide header/footer, `home/` for home-page-only sections, `product/` for product listing/detail pieces). Every
SVG icon is its own component file under `frontend/src/components/icons/`, even when only one component uses it. All
backend calls go through `frontend/src/lib/api/`; no component calls `fetch` directly. Shared visual tokens (accent
color, background/foreground) live in `globals.css`'s `@theme` block; reuse `CtaLink` for button-styled links rather
than duplicating its class list.

Image URLs are relative (`/media/<file>`) and reach the backend through the site's own origin: Caddy in production, a
Next.js rewrite in development. Any image-bearing field must render conditionally (placeholder when absent) and must
also recover from a present-but-unreachable URL via the image element's error event, not just a null/empty check — a URL can be non-null and still fail to load.

Frontend tests favor a small number of behavior-focused areas (API response/error handling, shared formatting
utilities, section-level rendering, and components with real conditional or interactive logic) over one test file
per component. `async` Server Components are not currently unit-testable with Vitest; cover them with end-to-end
tests once that tooling is adopted, not with additional unit tests.

## Delivery sequence

1. Foundation: repository, applications, PostgreSQL/Compose, Flyway, tests, and basic lint/static-quality tooling using
   the chosen stack's standard capabilities.
2. Product/Variant/Category: persistence, migrations, catalog query services, public read API, tests.
3. Storefront: home, catalog, categories, details/variant selection, site-wide header/footer, a static contact page,
   responsive Persian RTL.
4. Discovery: search, filters, sorting, pagination.
5. Cart: variant operations, totals, stock validation.
6. Checkout/orders: form, creation, snapshots, confirmation, numbers, statuses.
7. Administration: authentication/authorization and product, variant, category, order, and image management APIs.
8. Hardening: security, architecture, performance, accessibility, SEO, tests, documentation reviews. Quality rules apply
   throughout. Includes a PostgreSQL `lock_timeout` for checkout/cart transactions: row locks wait indefinitely by
   default, so a hung transaction holding a variant lock would stall every checkout of that variant. Also includes
   limiting repeated failed admin logins (per username and client), which Phase 7 deliberately leaves out; backups of
   the database together with the image directory; Next.js optimization of uploaded images; lossless metadata removal
   from uploads; and, if unused image files accumulate, a cleanup job. Such a job may only delete a file that no
   product, category, or order item names, and must skip recent files: an upload writes its file before the
   transaction that stores the name commits.

## Scope boundary

Unless explicitly requested, exclude customer registration, real payments, social login, reviews, wishlists,
discounts/loyalty, recommendations/AI, advanced analytics, multi-vendor selling, and multiple warehouses.

No microservices, Kubernetes, dedicated search engine, event-driven architecture, or speculative services/frameworks
(including Redis, Kafka/RabbitMQ, GraphQL, CQRS, event sourcing). Add infrastructure and abstractions only for concrete
requirements.