# Figure Note MVP Design

**Status:** Approved for autonomous implementation on 2026-07-16.

## 1. Product Goal

Figure Note is a lightweight, local-first Markdown note application for Android, iOS, Desktop, and Kotlin/Wasm. An authenticated user can create a private draft instantly, edit it offline, organize it with explicit `#tags`, switch between highlighted Markdown source and rendered preview, and deliberately publish selected notes.

Published notes appear in an anonymous public feed, have stable share links, and are visible on a public author profile. The product remains intentionally small: it is a fast personal note tool with selective publishing, not a social network or collaborative editor.

## 2. Confirmed Scope

### 2.1 Authentication

- Email/password registration and login.
- Google OpenID Connect login.
- A first-time Google user completes a short onboarding step to choose an available handle. If the verified Google email already belongs to another account, login stops with an account-link-required response.
- Short-lived RSA-signed access JWTs and rotating opaque refresh tokens.
- Passwords use Argon2id.
- A Google identity is never merged into an existing password account by email alone. The user must sign in to the existing account and explicitly connect Google in settings.
- Email verification and password reset are not part of the MVP.

### 2.2 Notes

- `+` and `Cmd/Ctrl+N` immediately create an untitled private draft and open the editor.
- New notes are private by default.
- Notes support a title, Markdown body, explicit tags, visibility, revisions, timestamps, and deletion tombstones.
- Tags are metadata entered separately from the body and rendered as `#tag`; inline Markdown hashtags are not parsed as tags.
- The source editor highlights Markdown syntax and fenced code. Preview renders Markdown and highlights fenced code.
- Phones switch between Source and Preview. Wide layouts show a resizable Source/Preview split and allow either pane to enter focus mode.
- Autosave is local and immediate. Network synchronization is asynchronous.

### 2.3 Publishing and Discovery

- The first transition from Private to Public requires confirmation.
- Publishing creates a stable public URL.
- Later edits update the public note after synchronization.
- Unpublishing immediately removes the note from public queries; its public URL returns 404.
- Anonymous users can browse a cursor-paginated public feed, filter by tag, open public notes, and view public author profiles.
- Public queries and public activity never expose private notes, private counters, email addresses, tombstones, or synchronization metadata.

### 2.4 Activity

- The signed-in profile shows an annual editing heatmap and a 30-day created/published trend.
- Public profiles show an annual public-edit heatmap and a 30-day published/public-edit trend. They never reuse private creation or edit counters.
- The heatmap uses Kizitonwose Calendar; the trend uses ComposeCharts.

## 3. Repository and Module Architecture

The project uses a balanced shared-first structure:

- `shared`: shared Compose UI, Voyager routes, presentation state, domain behavior, repositories, Ktor client, local-first synchronization, and platform capability interfaces.
- `api-contract`: Kotlin Multiplatform wire DTOs, validation shapes, cursor envelopes, and error payloads shared by client and server. It contains no ORM entities.
- `server`: a Vert.x 5.1.3 modular monolith using Vert.x Web, Hibernate Reactive, and PostgreSQL.
- `androidApp`, `iosApp`, `desktopApp`, `webApp`: thin launchers and platform integration composition roots.

Within `shared`, code is grouped by responsibility rather than by platform:

- `core/model`: immutable domain models and value objects.
- `core/design`: design tokens and shared visual primitives.
- `core/platform`: capability interfaces implemented in platform source sets.
- `core/network`: Ktor transport, authentication refresh, and DTO mapping.
- `core/database`: local database contracts and transactions.
- `core/sync`: outbox, push/pull orchestration, conflict resolution, and status.
- `feature/auth`, `feature/notes`, `feature/editor`, `feature/explore`, `feature/activity`, `feature/profile`: route state, ViewModels, and composables.

Dependencies are wired explicitly through a small `AppContainer`; no runtime DI framework is added.

## 4. Platform Capability Interfaces

`commonMain` owns stable interfaces. A named library is used directly on every target it supports. Unsupported targets implement the same interface with another library or native platform APIs. Feature code never branches on platform.

Required capabilities include:

- `LocalDatabase`: Room on Android, iOS, and Desktop; IndexedDB on Wasm.
- `SecureTokenStore`: Android Keystore-backed storage, Apple Keychain, macOS Keychain/Windows Credential Manager/Linux Secret Service with an explicit encrypted-file fallback, and an HttpOnly refresh cookie for Wasm. Browser JavaScript never receives the refresh token.
- `GlassRenderer`: AndroidLiquidGlass where supported; a native or Compose shader/translucent fallback elsewhere.
- `BlurRenderer`: Cloudy where supported; native blur or a non-blurred translucent surface fallback elsewhere.
- `ContentDigest`: Okio-backed SHA-256/content buffering where supported; Web Crypto/native equivalent elsewhere. It supplies content fingerprints for outbox coalescing and cache identity.
- `PagedCollection`: AndroidX Paging where supported; an equivalent cursor-window implementation on unsupported targets.
- `CachedStore`: MobileNativeFoundation Store where supported; the same repository contract backed by local flows and Ktor elsewhere.
- `OAuthLauncher`, `ShareGateway`, `FileGateway`, `NetworkMonitor`, and `AppLifecycle`: narrow system integration boundaries.

All fallbacks must preserve behavior and accessibility, even when they cannot reproduce the exact GPU effect.

## 5. Required Library Map

Every user-selected library must have a production use, not merely a dependency declaration:

| Library | Production responsibility |
| --- | --- |
| AndroidLiquidGlass | Refractive glass surfaces through `GlassRenderer` |
| Cloudy | Background blur behind glass surfaces and overlays |
| Kizitonwose Calendar | Annual activity heatmap |
| Compose Icons | All interface icons with a single optical/stroke convention |
| Multiplatform Markdown Renderer | Markdown preview and fenced-code rendering |
| ComposeCharts | 30-day created/published activity trend |
| Ktor | Auth, sync, public feed, profile, and image metadata HTTP client |
| Coil | Google avatars and remote Markdown images where supported |
| Okio | Content fingerprints, buffered Markdown transfer, and cache identity |
| AndroidX Paging | Private note list and public feed pagination where supported |
| kotlinx.serialization | API contracts, cursors, errors, and local queued operation payloads |
| Room 3 | Android/iOS/Desktop local source of truth |
| Store | Cache/network coordination behind the repository contract |
| Voyager | Shared route model and navigation |
| Multiplatform Settings | Non-secret preferences such as theme, editor split, and last-used filters |

If a library lacks a target, its platform implementation is substituted behind the capability interface described above. No target is removed.

## 6. Client Data Architecture

The UI observes local storage only. Remote responses are never rendered directly.

For a local edit, one database transaction:

1. writes the note and tag relationships;
2. increments its local edit generation;
3. computes a content fingerprint;
4. creates or coalesces an outbox operation;
5. updates the local activity projection.

Store-backed repositories expose stable flows to ViewModels. Paging or its cursor fallback reads those repositories. Ktor is restricted to remote data sources and the synchronization engine.

Multiplatform Settings stores only non-sensitive preferences. Access and refresh tokens never enter Settings. Access tokens remain in memory; refresh material uses `SecureTokenStore` or browser cookie/session completion flows.

## 7. Synchronization Protocol

Every queued mutation has a UUID operation ID and a base server revision. The server stores processed operation IDs per owner, making retries idempotent.

Successful mutations increment:

- the entity revision, used for optimistic conflict detection; and
- a globally ordered sync version, used by opaque owner-scoped pull cursors.

Push returns an acknowledgement, a validation rejection, or the current remote entity on conflict. Pull returns changed notes, tags, relationships, and tombstones after the cursor.

On conflict:

- the server version replaces the canonical local entity;
- the unsynchronized local Markdown becomes a new private conflict copy;
- the conflict copy is never public, even when the original was public;
- the user sees a persistent recovery notice with actions to review or delete the copy.

Synchronization runs at app start, foreground resume, network recovery, manual retry, successful session refresh, and after local writes with debounce/backoff. The MVP does not promise execution after the operating system terminates the app.

## 8. Server Architecture

The server is one Vert.x application with isolated packages for:

- `auth`: registration, login, refresh rotation, logout, Google OIDC, and explicit identity linking;
- `notes`: ownership validation and note/tag persistence;
- `sync`: idempotent push/pull, revisions, cursors, and tombstones;
- `public`: anonymous feed, public detail, tag filter, and author profile queries;
- `activity`: private and public daily projections.

HTTP handlers validate and map DTOs, then call services. Services own transactions and domain rules. Reactive repositories own Hibernate queries. No blocking JDBC or password hashing runs on a Vert.x event-loop thread; Argon2id is isolated on a bounded worker executor.

`server/src/main/resources/schema.sql` is the initialization source of truth. Hibernate uses schema validation and never creates or mutates production tables.

## 9. Data Model

The schema contains:

- `users`: normalized email, handle, display name, avatar URL, timestamps;
- `password_credentials`: one Argon2id hash per password account;
- `external_identities`: provider and provider subject, unique per provider;
- `refresh_sessions`: hashed rotating token, token family, replacement link, expiry, and revocation state;
- `oauth_transactions`: short-lived state, nonce, verifier challenge, return target, and one-time completion code;
- `notes`: owner, title, Markdown, visibility, content fingerprint, revision, sync version, publication/deletion timestamps;
- `tags`: owner-scoped name and normalized name, revision, sync version, and tombstone;
- `note_tags`: owner-safe many-to-many relationship;
- `processed_operations`: owner-scoped idempotency result;
- `note_activity_daily`: private-edit, public-edit, created, and published counters per owner/day. Public endpoints select only public-edit and published counters.

Limits:

- title: 160 characters;
- Markdown: 512 KiB UTF-8;
- tag: 1–32 characters;
- tags per note: 20;
- handle: 3–30 lowercase URL-safe characters.

Database constraints are the final enforcement layer. Application validation produces field-specific errors before a constraint is reached.

## 10. API Shape

All JSON endpoints live under `/v1`.

Authentication:

- `POST /v1/auth/register`
- `POST /v1/auth/login`
- `POST /v1/auth/refresh`
- `POST /v1/auth/logout`
- `POST /v1/auth/google/authorize`
- `GET /v1/auth/google/callback`
- `POST /v1/auth/google/complete`
- `POST /v1/me/identities/google/link`
- `DELETE /v1/me/identities/google`

Synchronization and account data:

- `POST /v1/sync/push`
- `GET /v1/sync/pull?cursor=...`
- `GET /v1/me`
- `GET /v1/me/activity`

Anonymous public data:

- `GET /v1/public/notes?cursor=...&tag=...`
- `GET /v1/public/notes/{noteId}`
- `GET /v1/public/authors/{handle}`
- `GET /v1/public/authors/{handle}/notes?cursor=...&tag=...`
- `GET /v1/public/authors/{handle}/activity`

Errors use `{ code, message, fieldErrors, requestId }`. Cursors are opaque strings; clients do not inspect their contents.

## 11. Interface Design

The shared theme uses cool zinc neutrals and one restrained teal accent in light and dark modes. Pure black, neon glows, purple gradients, excessive shadows, and decorative emoji are excluded.

All principal surfaces use a coherent glass material because this was explicitly selected. Performance is protected by:

- one blur owner per visual layer;
- no recursively blurred nested surfaces;
- static blur snapshots for scrolling lists where needed;
- a translucent solid fallback with a fine inner edge when live blur is unavailable or expensive;
- transform/opacity-only motion and a reduced-motion mode.

Phone navigation uses a bottom bar. Tablet, Desktop, and Web use a narrow sidebar. Both expose Notes, Explore, Activity, and Profile through the same Voyager routes.

The visual hierarchy comes from spacing, dividers, typography, and restrained material differences rather than generic card grids. Shared components use state-down/events-up APIs and provide layout-matched loading skeletons, useful empty states, inline error messages, retry actions, pressed states, keyboard focus, and accessible semantics.

## 12. Core Screens

- Startup/session restoration.
- Register, login, Google OIDC completion, and explicit account-linking settings.
- Notes list grouped/filterable by explicit tags and paged from local storage.
- Editor with title, tags, Source/Preview, split/focus modes, autosave/sync state, visibility, delete, and share.
- Explore public feed with tag filter and cursor pagination.
- Public note detail and public author profile.
- Activity with Calendar heatmap and ComposeCharts trend.
- Profile/settings with theme, editor preferences, connected identities, logout, and synchronization recovery.

## 13. Error Handling and Recovery

- Validation errors remain next to their fields.
- Authentication expiry triggers one single-flight refresh; queued requests then retry once.
- Refresh reuse revokes the token family and returns the user to login without deleting local notes.
- Network errors retain outbox work and show a non-blocking offline state.
- Repeated sync failures expose an actionable persistent banner and per-operation details.
- Corrupt or incompatible local data fails closed and offers an export/reset recovery path without silently discarding Markdown.
- Public queries return the same 404 for nonexistent, private, unpublished, or deleted notes.
- Logs exclude passwords, access/refresh tokens, Google secrets, and note bodies.

## 14. Verification Strategy

Implementation proceeds in test-first vertical slices.

- `api-contract`: round-trip serialization, stable discriminators, opaque cursors, and safe public DTO tests.
- `server`: unit tests for validation and security rules; route tests; Hibernate/PostgreSQL integration tests with Testcontainers; private-leak regression tests.
- `shared`: repository, store, paging fallback, outbox, conflict, refresh, ViewModel, and platform capability contract tests.
- UI: state-driven tests for loading, empty, error, offline, conflict, publishing, and reduced motion; screenshot/manual checks at phone and wide sizes.
- Build matrix: Android debug APK, iOS simulator framework, Desktop JVM app, and Wasm production bundle.
- End-to-end smoke: register/login, Google completion boundary, offline create/edit, reconnection sync, conflict copy, publish/unpublish, anonymous feed, public profile, heatmap, and trend chart.

Each named library must pass a target compatibility gate before feature work proceeds. The gate records which targets use the library directly and which target implementations use a fallback.

## 15. Explicit Non-Goals

Email verification, password reset, comments, likes, follows, collaboration, CRDT editing, attachments, push notifications, server full-text search, SSR, and guaranteed post-termination background synchronization are excluded from the MVP.

Remote images referenced by Markdown may be displayed through Coil or a platform fallback, but Figure Note does not host or upload image files.

## 16. MVP Acceptance Criteria

The MVP is complete only when:

1. all four clients build and launch;
2. email/password and Google login work with safe account linking;
3. a note can be created and edited offline, then synchronized after reconnection;
4. a concurrent revision produces a private conflict copy without leaking content;
5. source and preview syntax highlighting work at phone and wide layouts;
6. tags organize private notes and filter public content;
7. notes are private by default and deliberate publishing produces a stable anonymous URL;
8. unpublishing removes all public access;
9. public feed/profile/activity queries cannot reveal private data;
10. Calendar heatmap and ComposeCharts trend show the correct visibility-scoped activity;
11. every named library has verified production usage or a documented platform implementation behind the same capability interface;
12. schema initialization, contract tests, server tests, shared tests, build matrix, and end-to-end smoke checks pass.
