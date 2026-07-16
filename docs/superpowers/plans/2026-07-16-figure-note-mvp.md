# Figure Note MVP Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Build and verify the complete Figure Note local-first Markdown application on Android, iOS, Desktop, and Kotlin/Wasm with a Vert.x/Hibernate Reactive/PostgreSQL backend.

**Architecture:** Thin platform launchers host a shared-first Compose application. Shared feature code reads a local source of truth and synchronizes idempotent outbox operations with a Vert.x modular monolith; platform-specific libraries and native APIs implement narrow `commonMain` capability interfaces.

**Tech Stack:** Kotlin 2.4, Compose Multiplatform 1.11, Vert.x 5.1.3, Hibernate Reactive, PostgreSQL 17, Ktor 3.5, Room 3, Store 5, Voyager, AndroidLiquidGlass, Cloudy, Kizitonwose Calendar, ComposeCharts, Multiplatform Markdown Renderer, Coil, Okio, Paging, kotlinx.serialization, Multiplatform Settings.

---

## Execution Rules

- Keep production files focused; one public type or tightly related type family per file.
- Write the failing behavior test before production code.
- Run the narrow test, then the owning module test, then the relevant target compilation.
- Commit after each numbered task; never mix unrelated user work.
- `schema.sql` is authoritative. Hibernate uses validation only.
- Never block a Vert.x event-loop thread with JDBC or Argon2 work.
- The UI observes local storage only; remote DTOs are mapped into local entities before presentation.
- Every named library needs production usage and target compilation evidence in `docs/dependency-compatibility.md`.

## File Map

### Existing files to replace or extend

- `gradle/libs.versions.toml`: all locked versions and aliases.
- `shared/build.gradle.kts`: shared targets, KSP/Room, UI/data dependencies, and target-specific engines.
- `server/build.gradle.kts`: Vert.x, Hibernate Reactive, auth/security, and Testcontainers dependencies.
- `api-contract/src/commonMain/...`: wire DTOs only.
- `server/src/main/resources/schema.sql`: full PostgreSQL initialization schema.
- `shared/src/commonMain/kotlin/com/lestere/figurenote/App.kt`: application composition root.
- `README.md`: local setup, environment, run, and verification instructions.

### New client package roots

- `shared/src/commonMain/kotlin/com/lestere/figurenote/core/model/`: immutable domain models.
- `shared/src/commonMain/kotlin/com/lestere/figurenote/core/platform/`: capability interfaces.
- `shared/src/commonMain/kotlin/com/lestere/figurenote/core/database/`: local-store contracts.
- `shared/src/commonMain/kotlin/com/lestere/figurenote/core/network/`: Ktor transport and auth refresh.
- `shared/src/commonMain/kotlin/com/lestere/figurenote/core/sync/`: outbox orchestration and conflicts.
- `shared/src/commonMain/kotlin/com/lestere/figurenote/core/design/`: theme, glass, icons, and state surfaces.
- `shared/src/commonMain/kotlin/com/lestere/figurenote/feature/`: auth, notes, editor, explore, activity, profile.
- `shared/src/{androidMain,iosMain,jvmMain,wasmJsMain}/.../platform/`: concrete capability implementations.

### New server package roots

- `server/src/main/kotlin/com/lestere/figurenote/server/http/`: router, request context, errors, JSON.
- `server/src/main/kotlin/com/lestere/figurenote/server/auth/`: password, JWT, refresh, OIDC.
- `server/src/main/kotlin/com/lestere/figurenote/server/notes/`: note/tag domain and persistence.
- `server/src/main/kotlin/com/lestere/figurenote/server/sync/`: idempotent push/pull.
- `server/src/main/kotlin/com/lestere/figurenote/server/publicfeed/`: anonymous safe projections.
- `server/src/main/kotlin/com/lestere/figurenote/server/activity/`: visibility-scoped daily projections.

## Task 1: Lock Dependencies and Establish the Build Matrix

**Files:**
- Modify: `gradle/libs.versions.toml`
- Modify: `build.gradle.kts`
- Modify: `shared/build.gradle.kts`
- Modify: `server/build.gradle.kts`
- Create: `docs/dependency-compatibility.md`

- [ ] **Step 1: Record the exact dependency matrix**

Create the table with these locked catalog releases and direct target evidence:

```markdown
| Capability | Coordinate | Version | Targets verified by Gradle |
| --- | --- | --- | --- |
| Liquid glass | io.github.kyant0:backdrop | 2.0.0 | Task 1 compile gate |
| Blur | com.github.skydoves:cloudy | 0.7.1 | Task 1 compile gate |
| Calendar | com.kizitonwose.calendar:compose-multiplatform | 2.10.1 | Task 1 compile gate |
| Icons | moe.tlaster.compose.icons:tabler-icons | 1.3.0 | Task 1 compile gate |
| Markdown | com.mikepenz:multiplatform-markdown-renderer-m3 | 0.43.0 | Task 1 compile gate |
| Markdown code | com.mikepenz:multiplatform-markdown-renderer-code | 0.43.0 | Task 1 compile gate |
| Charts | io.github.ehsannarmani:compose-charts | 0.2.5 | Task 1 compile gate |
| Ktor | io.ktor:ktor-client-core | 3.5.1 | Task 1 compile gate |
| Coil | io.coil-kt.coil3:coil-compose | 3.5.0 | Task 1 compile gate |
| Okio | com.squareup.okio:okio | 3.17.0 | Task 1 compile gate |
| Paging | androidx.paging:paging-common | 3.5.0 | Task 1 compile gate |
| Serialization | org.jetbrains.kotlinx:kotlinx-serialization-json | 1.11.0 | Task 1 compile gate |
| Room | androidx.room3:room3-runtime | 3.0.0 | Task 1 compile gate |
| Store | org.mobilenativefoundation.store:store5 | 5.1.0-alpha10 | Task 1 compile gate |
| Voyager | cafe.adriel.voyager:voyager-navigator | 2.2.21-1.10.3 | Task 1 compile gate |
| Settings | com.russhwolf:multiplatform-settings | 1.3.0 | Task 1 compile gate |
```

- [ ] **Step 2: Add catalog aliases and required plugins**

Add explicit aliases for KSP, Room, Ktor engines/content negotiation, Coil Ktor networking, all UI libraries, bcrypt/Argon2, JWT, Hibernate Validator, and Logback. Keep Vert.x at `5.1.3`. Use JVM 21 for shared/Desktop libraries that publish Java 21 bytecode and JVM 17 for `server` unless dependency resolution proves 21 is required.

The catalog must contain these exact primary aliases before the compile gate:

```toml
[versions]
liquidGlass = "2.0.0"
cloudy = "0.7.1"
calendar = "2.10.1"
composeIcons = "1.3.0"
markdownRenderer = "0.43.0"
composeCharts = "0.2.5"
ktor = "3.5.1"
coil = "3.5.0"
okio = "3.17.0"
paging = "3.5.0"
room3 = "3.0.0"
store = "5.1.0-alpha10"
voyager = "2.2.21-1.10.3"
settings = "1.3.0"

[libraries]
liquid-glass = { module = "io.github.kyant0:backdrop", version.ref = "liquidGlass" }
cloudy = { module = "com.github.skydoves:cloudy", version.ref = "cloudy" }
calendar = { module = "com.kizitonwose.calendar:compose-multiplatform", version.ref = "calendar" }
compose-icons-tabler = { module = "moe.tlaster.compose.icons:tabler-icons", version.ref = "composeIcons" }
markdown-renderer-m3 = { module = "com.mikepenz:multiplatform-markdown-renderer-m3", version.ref = "markdownRenderer" }
markdown-renderer-code = { module = "com.mikepenz:multiplatform-markdown-renderer-code", version.ref = "markdownRenderer" }
compose-charts = { module = "io.github.ehsannarmani:compose-charts", version.ref = "composeCharts" }
ktor-client-core = { module = "io.ktor:ktor-client-core", version.ref = "ktor" }
coil-compose = { module = "io.coil-kt.coil3:coil-compose", version.ref = "coil" }
okio = { module = "com.squareup.okio:okio", version.ref = "okio" }
paging-common = { module = "androidx.paging:paging-common", version.ref = "paging" }
room3-runtime = { module = "androidx.room3:room3-runtime", version.ref = "room3" }
store5 = { module = "org.mobilenativefoundation.store:store5", version.ref = "store" }
voyager-navigator = { module = "cafe.adriel.voyager:voyager-navigator", version.ref = "voyager" }
multiplatform-settings = { module = "com.russhwolf:multiplatform-settings", version.ref = "settings" }
```

- [ ] **Step 3: Run the dependency-only compile gates**

Run:

```bash
./gradlew :shared:compileKotlinAndroid :shared:compileKotlinJvm
./gradlew :shared:compileKotlinIosSimulatorArm64 :shared:compileKotlinWasmJs
./gradlew :server:compileKotlin
```

Expected: every command succeeds. When a library has no artifact for a target, move only that alias to supported source sets, add the capability fallback task to the matrix, and rerun until green.

- [ ] **Step 4: Commit the build baseline**

```bash
git add gradle/libs.versions.toml build.gradle.kts shared/build.gradle.kts server/build.gradle.kts docs/dependency-compatibility.md
git commit -m "build: lock multiplatform dependency matrix"
```

## Task 2: Finalize Wire Contracts and PostgreSQL Schema

**Files:**
- Modify: `api-contract/src/commonMain/kotlin/com/lestere/figurenote/contract/auth/AuthDtos.kt`
- Modify: `api-contract/src/commonMain/kotlin/com/lestere/figurenote/contract/notes/NoteDtos.kt`
- Modify: `api-contract/src/commonMain/kotlin/com/lestere/figurenote/contract/sync/SyncDtos.kt`
- Modify: `api-contract/src/commonMain/kotlin/com/lestere/figurenote/contract/publicfeed/PublicDtos.kt`
- Create: `api-contract/src/commonMain/kotlin/com/lestere/figurenote/contract/activity/ActivityDtos.kt`
- Modify: `api-contract/src/commonTest/kotlin/com/lestere/figurenote/contract/CompleteContractTest.kt`
- Modify: `server/src/main/resources/schema.sql`
- Modify: `server/src/test/kotlin/com/lestere/figurenote/server/persistence/SchemaIntegrationTest.kt`

- [ ] **Step 1: Write failing contract tests for the approved wire shape**

Add assertions covering first-time Google onboarding, account-link-required errors, note fingerprints, tag IDs, activity visibility, HttpOnly-browser refresh responses, and all sealed sync result discriminators.

```kotlin
@Test
fun publicActivityContainsNoPrivateCounters() {
    val encoded = json.encodeToString(
        PublicActivityDto(
            days = listOf(PublicActivityDayDto("2026-07-16", publicEdits = 3, published = 1)),
        ),
    )
    assertFalse(encoded.contains("private", ignoreCase = true))
    assertFalse(encoded.contains("created", ignoreCase = true))
}
```

- [ ] **Step 2: Run the contract test and verify failure**

Run: `./gradlew :api-contract:allTests`

Expected: FAIL because `PublicActivityDto` and the new fields do not exist.

- [ ] **Step 3: Implement DTOs with stable serial names**

Use strings for UUID/Instant values at the wire boundary, lowercase `private`/`public` enum names, `type` as the sealed discriminator, nullable opaque cursors, and no persistence-only fields in public DTOs.

- [ ] **Step 4: Extend schema tests before schema changes**

Assert exact tables, case-insensitive email/handle uniqueness, private default, note/tag limits, owner-safe `note_tags`, refresh family constraints, public-only partial indexes, activity non-negative counters, and monotonic `sync_version_seq`.

- [ ] **Step 5: Run schema tests and verify failure**

Run: `./gradlew :server:test --tests '*SchemaIntegrationTest'`

Expected: FAIL for missing `avatar_url`, `content_fingerprint`, and expanded activity counters.

- [ ] **Step 6: Implement the final schema**

`note_activity_daily` must use this visibility-safe shape:

```sql
CREATE TABLE note_activity_daily (
    owner_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    activity_date DATE NOT NULL,
    private_edit_count INTEGER NOT NULL DEFAULT 0 CHECK (private_edit_count >= 0),
    public_edit_count INTEGER NOT NULL DEFAULT 0 CHECK (public_edit_count >= 0),
    created_count INTEGER NOT NULL DEFAULT 0 CHECK (created_count >= 0),
    published_count INTEGER NOT NULL DEFAULT 0 CHECK (published_count >= 0),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (owner_id, activity_date)
);
```

Add the other approved fields and constraints without ORM-generated DDL.

- [ ] **Step 7: Run contract and schema tests**

Run: `./gradlew :api-contract:allTests :server:test --tests '*SchemaIntegrationTest'`

Expected: PASS.

- [ ] **Step 8: Commit contracts and schema**

```bash
git add api-contract server/src/main/resources/schema.sql server/src/test/kotlin/com/lestere/figurenote/server/persistence/SchemaIntegrationTest.kt
git commit -m "feat: define API contracts and database schema"
```

## Task 3: Build the Vert.x HTTP and Persistence Foundation

**Files:**
- Create: `server/src/main/kotlin/com/lestere/figurenote/server/Main.kt`
- Create: `server/src/main/kotlin/com/lestere/figurenote/server/http/RouterFactory.kt`
- Create: `server/src/main/kotlin/com/lestere/figurenote/server/http/ApiFailure.kt`
- Create: `server/src/main/kotlin/com/lestere/figurenote/server/http/RequestIdHandler.kt`
- Create: `server/src/main/kotlin/com/lestere/figurenote/server/persistence/HibernateFactory.kt`
- Modify: `server/src/main/kotlin/com/lestere/figurenote/server/config/AppConfig.kt`
- Modify: `server/src/test/kotlin/com/lestere/figurenote/server/http/RouterFactoryTest.kt`

- [ ] **Step 1: Extend failing HTTP tests**

Cover liveness, readiness, configured CORS, JSON content type, 512 KiB note-body limit, uniform 404/405/validation errors, request IDs, and redacted exception messages.

- [ ] **Step 2: Run the route test and verify failure**

Run: `./gradlew :server:test --tests '*RouterFactoryTest'`

Expected: FAIL because `RouterFactory` is not implemented.

- [ ] **Step 3: Implement the router boundary**

Use `BodyHandler`, explicit route ordering, one failure handler, and dependency-injected route installers:

```kotlin
class RouterFactory(
    private val vertx: Vertx,
    private val allowedOrigins: Set<String>,
    private val readinessProbe: suspend () -> Boolean,
    private val installers: List<(Router) -> Unit> = emptyList(),
) {
    fun create(): Router = Router.router(vertx).also { router ->
        router.route().handler(RequestIdHandler())
        router.route().handler(BodyHandler.create().setBodyLimit(540_672))
        installers.forEach { it(router) }
        router.route().failureHandler(ApiFailure.handler())
    }
}
```

- [ ] **Step 4: Configure Hibernate Reactive in validation mode**

Create the `Mutiny.SessionFactory` once at startup, set `jakarta.persistence.schema-generation.database.action=none`, set `hibernate.hbm2ddl.auto=validate`, and close it during Vert.x shutdown.

- [ ] **Step 5: Run server foundation tests**

Run: `./gradlew :server:test --tests '*AppConfigTest' --tests '*RouterFactoryTest'`

Expected: PASS.

- [ ] **Step 6: Commit the server foundation**

```bash
git add server
git commit -m "feat: establish Vert.x service foundation"
```

## Task 4: Implement Password, JWT, Refresh, and Google OIDC Authentication

**Files:**
- Create: `server/src/main/kotlin/com/lestere/figurenote/server/auth/AuthRoutes.kt`
- Create: `server/src/main/kotlin/com/lestere/figurenote/server/auth/AuthService.kt`
- Create: `server/src/main/kotlin/com/lestere/figurenote/server/auth/PasswordHasher.kt`
- Create: `server/src/main/kotlin/com/lestere/figurenote/server/auth/JwtIssuer.kt`
- Create: `server/src/main/kotlin/com/lestere/figurenote/server/auth/RefreshTokenService.kt`
- Create: `server/src/main/kotlin/com/lestere/figurenote/server/auth/GoogleOidcService.kt`
- Create: `server/src/main/kotlin/com/lestere/figurenote/server/auth/AuthRepository.kt`
- Test: `server/src/test/kotlin/com/lestere/figurenote/server/auth/AuthServiceTest.kt`
- Test: `server/src/test/kotlin/com/lestere/figurenote/server/auth/RefreshTokenServiceTest.kt`
- Test: `server/src/test/kotlin/com/lestere/figurenote/server/auth/GoogleOidcServiceTest.kt`

- [ ] **Step 1: Write failing authentication behavior tests**

Test email normalization, duplicate registration, Argon2 verification, JWT claims/expiry, refresh rotation, replay family revocation, logout, OIDC state/nonce/PKCE checks, first-time handle onboarding, and explicit account linking.

```kotlin
@Test
fun googleEmailCollisionRequiresExplicitLink() = runTest {
    repository.insertPasswordUser("writer@example.com")
    val result = service.completeGoogle(identity(email = "writer@example.com", verified = true))
    assertIs<GoogleLoginResult.AccountLinkRequired>(result)
}
```

- [ ] **Step 2: Run tests and verify failure**

Run: `./gradlew :server:test --tests '*auth*'`

Expected: FAIL with unresolved auth services.

- [ ] **Step 3: Implement password and token primitives**

Hash passwords on a bounded worker executor. JWTs include `sub`, `sid`, `iat`, `exp`, and issuer/audience. Generate refresh tokens with 256 bits of entropy, store SHA-256 hashes only, rotate transactionally, and revoke the entire family on reuse.

- [ ] **Step 4: Implement Google authorization and completion**

Persist hashed state, nonce, verifier challenge, allowed return target, optional linking user, expiry, and one-time completion code. Validate Google issuer, audience, nonce, expiry, and verified email. Never merge by email.

- [ ] **Step 5: Add route tests for native and Wasm refresh semantics**

Native responses may return refresh material for secure storage. Wasm responses set a `Secure; HttpOnly; SameSite=Lax` refresh cookie and omit the token from JSON.

- [ ] **Step 6: Run authentication tests**

Run: `./gradlew :server:test --tests '*auth*'`

Expected: PASS.

- [ ] **Step 7: Commit authentication**

```bash
git add server/src/main/kotlin/com/lestere/figurenote/server/auth server/src/test/kotlin/com/lestere/figurenote/server/auth
git commit -m "feat: add secure email and Google authentication"
```

## Task 5: Implement Notes, Tags, Sync, Public Feed, and Activity

**Files:**
- Create: `server/src/main/kotlin/com/lestere/figurenote/server/notes/NoteEntity.kt`
- Create: `server/src/main/kotlin/com/lestere/figurenote/server/notes/TagEntity.kt`
- Create: `server/src/main/kotlin/com/lestere/figurenote/server/notes/NoteRepository.kt`
- Create: `server/src/main/kotlin/com/lestere/figurenote/server/sync/SyncService.kt`
- Create: `server/src/main/kotlin/com/lestere/figurenote/server/sync/SyncRoutes.kt`
- Create: `server/src/main/kotlin/com/lestere/figurenote/server/publicfeed/PublicRepository.kt`
- Create: `server/src/main/kotlin/com/lestere/figurenote/server/publicfeed/PublicRoutes.kt`
- Create: `server/src/main/kotlin/com/lestere/figurenote/server/activity/ActivityRepository.kt`
- Test: `server/src/test/kotlin/com/lestere/figurenote/server/sync/SyncServiceTest.kt`
- Test: `server/src/test/kotlin/com/lestere/figurenote/server/publicfeed/PublicLeakTest.kt`

- [ ] **Step 1: Write failing ownership, idempotency, conflict, and leak tests**

Cover private default, owner isolation, tag limits, operation replay, base-revision conflict, monotonic pull cursor, tombstones, first publication timestamp, unpublish 404, tag filter, and public activity containing only public counters.

- [ ] **Step 2: Run focused tests and verify failure**

Run: `./gradlew :server:test --tests '*SyncServiceTest' --tests '*PublicLeakTest'`

Expected: FAIL because persistence/services are missing.

- [ ] **Step 3: Implement reactive entities and repositories**

Map explicit table/column names. Repositories accept an authenticated owner ID rather than trusting owner IDs in DTOs. Public repositories hard-code `visibility = 'PUBLIC'` and `deleted_at IS NULL` in every query.

- [ ] **Step 4: Implement idempotent push and opaque pull**

Within one reactive transaction, check `processed_operations`, validate the base revision, apply note/tag membership and activity deltas, increment entity revision and `sync_version_seq`, then persist the serialized result.

- [ ] **Step 5: Implement cursor-paginated public projections**

Encode `(publishedAt, noteId)` and `(syncVersion, ownerId)` cursor payloads with authenticated encryption or an HMAC so clients cannot forge query state.

- [ ] **Step 6: Run all server tests**

Run: `./gradlew :server:test`

Expected: PASS with Docker available; otherwise only Testcontainers tests may be explicitly reported as environment-blocked.

- [ ] **Step 7: Commit server features**

```bash
git add server
git commit -m "feat: add notes sync public feed and activity APIs"
```

## Task 6: Define Shared Domain and Platform Capabilities

**Files:**
- Create: `shared/src/commonMain/kotlin/com/lestere/figurenote/core/model/Note.kt`
- Create: `shared/src/commonMain/kotlin/com/lestere/figurenote/core/model/Tag.kt`
- Create: `shared/src/commonMain/kotlin/com/lestere/figurenote/core/model/Session.kt`
- Create: `shared/src/commonMain/kotlin/com/lestere/figurenote/core/database/LocalDatabase.kt`
- Create: `shared/src/commonMain/kotlin/com/lestere/figurenote/core/sync/OutboxOperation.kt`
- Create: `shared/src/commonMain/kotlin/com/lestere/figurenote/core/platform/PlatformCapabilities.kt`
- Create: `shared/src/commonMain/kotlin/com/lestere/figurenote/core/platform/SecureTokenStore.kt`
- Create: `shared/src/commonMain/kotlin/com/lestere/figurenote/core/platform/GlassRenderer.kt`
- Create: `shared/src/commonTest/kotlin/com/lestere/figurenote/core/platform/CapabilityContractTest.kt`

- [ ] **Step 1: Write failing model invariant tests**

```kotlin
@Test
fun conflictCopyIsAlwaysPrivate() {
    val copy = Note.conflictCopyOf(publicNote(), id = "conflict-1", now = instant)
    assertEquals(NoteVisibility.Private, copy.visibility)
    assertNull(copy.publishedAt)
    assertTrue(copy.title.endsWith("(conflict)"))
}
```

- [ ] **Step 2: Run tests and verify failure**

Run: `./gradlew :shared:allTests`

Expected: FAIL because domain and capability types do not exist.

- [ ] **Step 3: Implement immutable domain types and capability interfaces**

```kotlin
interface PlatformCapabilities {
    val database: LocalDatabase
    val secureTokens: SecureTokenStore
    val glass: GlassRenderer
    val blur: BlurRenderer
    val digest: ContentDigest
    val oauth: OAuthLauncher
    val share: ShareGateway
    val files: FileGateway
    val network: NetworkMonitor
    val lifecycle: AppLifecycle
}
```

Define the minimal `LocalDatabase` and serializable `OutboxOperation` contracts required by `PlatformCapabilities`; Task 7 expands persistence behavior and Task 9 implements orchestration. Keep visual state and events in common code; platform objects expose capabilities, not feature logic.

- [ ] **Step 4: Implement Okio content digests and deterministic IDs**

Use Okio `ByteString.encodeUtf8().sha256().hex()` on supported targets and the capability fallback elsewhere. Hash normalized title, Markdown, visibility, and sorted tag IDs.

- [ ] **Step 5: Run shared tests**

Run: `./gradlew :shared:allTests`

Expected: PASS.

- [ ] **Step 6: Commit shared contracts**

```bash
git add shared/src/commonMain shared/src/commonTest
git commit -m "feat: define shared domain and platform capabilities"
```

## Task 7: Implement Local Storage, Preferences, and Secure Sessions

**Files:**
- Modify: `shared/src/commonMain/kotlin/com/lestere/figurenote/core/database/LocalDatabase.kt`
- Create: `shared/src/commonMain/kotlin/com/lestere/figurenote/core/database/LocalTransaction.kt`
- Create: `shared/src/commonTest/kotlin/com/lestere/figurenote/core/database/LocalDatabaseContract.kt`
- Create: `shared/src/androidMain/kotlin/com/lestere/figurenote/platform/AndroidDatabase.kt`
- Create: `shared/src/iosMain/kotlin/com/lestere/figurenote/platform/IosDatabase.kt`
- Create: `shared/src/jvmMain/kotlin/com/lestere/figurenote/platform/DesktopDatabase.kt`
- Create: `shared/src/wasmJsMain/kotlin/com/lestere/figurenote/platform/WasmDatabase.kt`
- Create: `shared/src/commonMain/kotlin/com/lestere/figurenote/core/platform/AppPreferences.kt`

- [ ] **Step 1: Write the shared local-database contract suite**

Test atomic note+outbox writes, tag membership, tombstones, cursor updates, coalescing, activity projections, flow invalidation, and account-scoped clearing.

- [ ] **Step 2: Run the host contract and verify failure**

Run: `./gradlew :shared:jvmTest --tests '*LocalDatabaseContract*'`

Expected: FAIL because no implementation exists.

- [ ] **Step 3: Implement Room 3 entities, DAOs, and database builder**

Use Room for Android, iOS, and Desktop with the same schema and migrations. A write transaction must call one API:

```kotlin
suspend fun saveNoteAndQueue(note: Note, operation: OutboxOperation) = transaction {
    notes.upsert(note)
    noteTags.replace(note.id, note.tagIds)
    outbox.coalesce(operation)
    activity.record(note)
}
```

- [ ] **Step 4: Implement the Wasm IndexedDB adapter**

Match the same contract using IndexedDB object stores and one read-write transaction for note, links, outbox, and activity. Do not expose IndexedDB types outside `wasmJsMain`.

- [ ] **Step 5: Implement Multiplatform Settings preferences**

Persist theme, reduced motion, editor focus/split ratio, last tag filter, and list density. Never persist tokens.

- [ ] **Step 6: Implement secure token stores**

Use platform-native credential APIs; Wasm stores no refresh token and relies on the server HttpOnly cookie. Add contract tests that reject Settings-backed token storage.

- [ ] **Step 7: Run storage and target compiles**

Run:

```bash
./gradlew :shared:jvmTest :shared:compileKotlinAndroid
./gradlew :shared:compileKotlinIosSimulatorArm64 :shared:compileKotlinWasmJs
```

Expected: PASS.

- [ ] **Step 8: Commit local storage**

```bash
git add shared
git commit -m "feat: add multiplatform local storage and preferences"
```

## Task 8: Implement Ktor, Store, and Paging Repositories

**Files:**
- Create: `shared/src/commonMain/kotlin/com/lestere/figurenote/core/network/ApiClient.kt`
- Create: `shared/src/commonMain/kotlin/com/lestere/figurenote/core/network/SessionAuthenticator.kt`
- Create: `shared/src/commonMain/kotlin/com/lestere/figurenote/core/data/NoteRepository.kt`
- Create: `shared/src/commonMain/kotlin/com/lestere/figurenote/core/data/PublicRepository.kt`
- Create: `shared/src/commonMain/kotlin/com/lestere/figurenote/core/data/PagedCollection.kt`
- Test: `shared/src/commonTest/kotlin/com/lestere/figurenote/core/network/ApiClientTest.kt`
- Test: `shared/src/commonTest/kotlin/com/lestere/figurenote/core/data/RepositoryTest.kt`

- [ ] **Step 1: Write failing Ktor and repository tests**

Test DTO mapping, request ID propagation, one single-flight refresh for concurrent 401s, one retry only, Store local/remote ordering, and cursor paging deduplication.

- [ ] **Step 2: Run tests and verify failure**

Run: `./gradlew :shared:allTests`

Expected: FAIL because client/repositories are missing.

- [ ] **Step 3: Implement the Ktor client**

Install `ContentNegotiation`, JSON, request timeout, default headers, and a custom authenticator. Use OkHttp on Android, Darwin on iOS, CIO on Desktop, and the Wasm engine in the browser.

- [ ] **Step 4: Implement Store-backed repositories**

Store fetchers call remote sources; sources of truth read/write local storage. Returned flows emit local data only. When Store is unavailable for a target, implement the same `CachedStore` contract with local flow + mutexed fetch.

- [ ] **Step 5: Implement paging**

Use Paging for private notes and public feed on supported targets. The fallback keeps an immutable item window keyed by cursor, suppresses duplicate IDs, and exposes load/empty/error/end states identical to the Paging adapter.

- [ ] **Step 6: Run tests and target compiles**

Run: `./gradlew :shared:allTests :shared:compileKotlinWasmJs`

Expected: PASS.

- [ ] **Step 7: Commit repositories**

```bash
git add shared
git commit -m "feat: add Ktor Store and paging repositories"
```

## Task 9: Implement Outbox Synchronization and Conflict Recovery

**Files:**
- Modify: `shared/src/commonMain/kotlin/com/lestere/figurenote/core/sync/OutboxOperation.kt`
- Create: `shared/src/commonMain/kotlin/com/lestere/figurenote/core/sync/SyncEngine.kt`
- Create: `shared/src/commonMain/kotlin/com/lestere/figurenote/core/sync/ConflictResolver.kt`
- Create: `shared/src/commonMain/kotlin/com/lestere/figurenote/core/sync/SyncStatus.kt`
- Test: `shared/src/commonTest/kotlin/com/lestere/figurenote/core/sync/SyncEngineTest.kt`

- [ ] **Step 1: Write failing synchronization tests**

Cover offline create/edit/delete, fingerprint coalescing, crash restart, duplicate acknowledgement, backoff, network recovery, expired session refresh, stale delete, and private conflict copies.

- [ ] **Step 2: Run tests and verify failure**

Run: `./gradlew :shared:allTests --tests '*SyncEngineTest*'`

Expected: FAIL because `SyncEngine` is missing.

- [ ] **Step 3: Implement the serialized sync loop**

Only one sync run may execute per account. Push a bounded batch, apply acknowledgements/conflicts/rejections transactionally, pull until `hasMore=false`, then commit the cursor.

```kotlin
suspend fun sync(reason: SyncReason): SyncResult = mutex.withLock {
    status.value = SyncStatus.Syncing(reason)
    runCatching { pushPending(); pullAll() }
        .fold(onSuccess = ::markSuccess, onFailure = ::markFailure)
}
```

- [ ] **Step 4: Implement conflict copies and visible recovery**

The remote entity becomes canonical. Save local Markdown under a new UUID, `PRIVATE`, no publication timestamp, and a conflict suffix. Keep rejected operations until the user retries or discards them.

- [ ] **Step 5: Wire lifecycle/network/manual triggers**

Trigger on startup, foreground, network recovery, successful refresh, debounced local writes, and explicit retry. Cancel cleanly when the account changes.

- [ ] **Step 6: Run shared tests**

Run: `./gradlew :shared:allTests`

Expected: PASS.

- [ ] **Step 7: Commit synchronization**

```bash
git add shared
git commit -m "feat: add resilient local-first synchronization"
```

## Task 10: Build the Shared Design System, Glass Material, and Navigation

**Files:**
- Create: `shared/src/commonMain/kotlin/com/lestere/figurenote/core/design/FigureTheme.kt`
- Create: `shared/src/commonMain/kotlin/com/lestere/figurenote/core/design/FigureColors.kt`
- Create: `shared/src/commonMain/kotlin/com/lestere/figurenote/core/design/GlassSurface.kt`
- Create: `shared/src/commonMain/kotlin/com/lestere/figurenote/core/design/AppIcon.kt`
- Create: `shared/src/commonMain/kotlin/com/lestere/figurenote/core/design/UiStateSurface.kt`
- Create: `shared/src/commonMain/kotlin/com/lestere/figurenote/navigation/AppNavigator.kt`
- Modify: `shared/src/commonMain/kotlin/com/lestere/figurenote/App.kt`

- [ ] **Step 1: Write failing design-state tests**

Test light/dark Zinc+Teal tokens, reduced motion, phone/wide breakpoint selection, navigation destinations, pressed/focused semantics, and fallback glass selection.

- [ ] **Step 2: Run tests and verify failure**

Run: `./gradlew :shared:allTests --tests '*design*'`

Expected: FAIL because theme/navigation types are missing.

- [ ] **Step 3: Implement shared tokens and state surfaces**

Use Zinc neutrals, one muted Teal accent, no pure black, 1 px refractive inner edges, restrained tinted shadows, and common skeleton/empty/error/offline/conflict components. All components take state above `modifier` and events below state.

- [ ] **Step 4: Implement real glass and blur usage**

Use AndroidLiquidGlass Backdrop as the shared primary material and Cloudy for static/overlay blur where their APIs compile. Own one backdrop per visual layer; never recursively blur list cards. Use a translucent inner-border fallback selected by `GlassRenderer` when live effects are unavailable or reduced.

- [ ] **Step 5: Implement Compose Icons and Voyager navigation**

Use one Tabler icon family with consistent sizing. Voyager owns Notes, Explore, Activity, and Profile routes. Phones render bottom navigation; wide windows render a side rail from the same route model.

- [ ] **Step 6: Run UI module tests and target compiles**

Run: `./gradlew :shared:allTests :androidApp:assembleDebug :desktopApp:compileKotlin :webApp:compileKotlinWasmJs`

Expected: PASS.

- [ ] **Step 7: Commit design system**

```bash
git add shared androidApp desktopApp webApp iosApp
git commit -m "feat: add shared glass design system and navigation"
```

## Task 11: Implement Authentication and Editor Features

**Files:**
- Create: `shared/src/commonMain/kotlin/com/lestere/figurenote/feature/auth/AuthViewModel.kt`
- Create: `shared/src/commonMain/kotlin/com/lestere/figurenote/feature/auth/AuthScreen.kt`
- Create: `shared/src/commonMain/kotlin/com/lestere/figurenote/feature/editor/EditorViewModel.kt`
- Create: `shared/src/commonMain/kotlin/com/lestere/figurenote/feature/editor/EditorScreen.kt`
- Create: `shared/src/commonMain/kotlin/com/lestere/figurenote/feature/editor/MarkdownSourceEditor.kt`
- Create: `shared/src/commonMain/kotlin/com/lestere/figurenote/feature/editor/MarkdownPreview.kt`
- Test: `shared/src/commonTest/kotlin/com/lestere/figurenote/feature/editor/EditorViewModelTest.kt`

- [ ] **Step 1: Write failing auth/editor ViewModel tests**

Cover field errors, Google completion/link-required state, immediate private draft creation, debounced autosave, explicit tags, publish confirmation, unpublish, phone/source switching, wide split ratio, and sync badges.

- [ ] **Step 2: Run tests and verify failure**

Run: `./gradlew :shared:allTests --tests '*AuthViewModelTest*' --tests '*EditorViewModelTest*'`

Expected: FAIL because feature state is missing.

- [ ] **Step 3: Implement authentication UI states**

Labels sit above inputs; helper and inline error text remain in layout. Google launches through `OAuthLauncher`. Account-link-required navigates to an authenticated settings action rather than silently merging.

- [ ] **Step 4: Implement immediate private draft and source editor**

`+` and `Cmd/Ctrl+N` call one repository method that commits an untitled private note and outbox record, then navigate by note ID. The editor highlights Markdown tokens and fenced code without mutating the underlying string.

- [ ] **Step 5: Implement Markdown preview and images**

Use Multiplatform Markdown Renderer M3 + code artifact. Use its Coil 3 integration or a custom image transformer backed by Coil for remote images. Block unsafe URL schemes.

- [ ] **Step 6: Implement adaptive Source/Preview layout**

Phones use a glass segmented control. Wide layouts use resizable panes and focus mode. Persist the split ratio and last mode through Multiplatform Settings.

- [ ] **Step 7: Run feature tests and target compiles**

Run: `./gradlew :shared:allTests :androidApp:assembleDebug :webApp:compileKotlinWasmJs`

Expected: PASS.

- [ ] **Step 8: Commit auth and editor**

```bash
git add shared
git commit -m "feat: add authentication and Markdown editor"
```

## Task 12: Implement Notes, Explore, Activity, and Profile Screens

**Files:**
- Create: `shared/src/commonMain/kotlin/com/lestere/figurenote/feature/notes/NotesScreen.kt`
- Create: `shared/src/commonMain/kotlin/com/lestere/figurenote/feature/explore/ExploreScreen.kt`
- Create: `shared/src/commonMain/kotlin/com/lestere/figurenote/feature/explore/PublicNoteScreen.kt`
- Create: `shared/src/commonMain/kotlin/com/lestere/figurenote/feature/activity/ActivityScreen.kt`
- Create: `shared/src/commonMain/kotlin/com/lestere/figurenote/feature/profile/ProfileScreen.kt`
- Test: `shared/src/commonTest/kotlin/com/lestere/figurenote/feature/PublicVisibilityTest.kt`

- [ ] **Step 1: Write failing presentation tests**

Cover tag grouping/filtering, paging load states, anonymous public navigation, unpublish removal, public profile projections, private/public activity separation, empty states, and retry actions.

- [ ] **Step 2: Run tests and verify failure**

Run: `./gradlew :shared:allTests --tests '*PublicVisibilityTest*'`

Expected: FAIL because screens/state reducers are missing.

- [ ] **Step 3: Implement notes and public paging screens**

Notes read local paging data and group/filter by explicit tags. Explore uses cursor paging, tag chips, stable item keys, and no private fields. Render list/card glass without per-row live blur recursion.

- [ ] **Step 4: Implement public detail and profile**

Public links are anonymously routable in Wasm. Coil renders Google avatars. A 404/private/unpublished/deleted response maps to the same not-found state.

- [ ] **Step 5: Implement required activity visualizations**

Use Kizitonwose Calendar to render the annual contribution-style heatmap. Use ComposeCharts for the 30-day created/published trend privately and public-edit/published trend publicly. Clamp counts and provide accessible textual summaries.

- [ ] **Step 6: Implement profile and recovery controls**

Show connected identities, theme/reduced motion/editor preferences, logout, sync status, failed operations, conflict copies, retry, discard, and safe local Markdown export.

- [ ] **Step 7: Run shared and platform builds**

Run:

```bash
./gradlew :shared:allTests :androidApp:assembleDebug
./gradlew :desktopApp:compileKotlin :webApp:wasmJsBrowserProductionWebpack
./gradlew :shared:linkDebugFrameworkIosSimulatorArm64
```

Expected: PASS.

- [ ] **Step 8: Commit remaining screens**

```bash
git add shared androidApp desktopApp webApp iosApp
git commit -m "feat: add notes explore activity and profile experiences"
```

## Task 13: End-to-End Verification, Documentation, and Release Hygiene

**Files:**
- Create: `docker-compose.yml`
- Create: `.env.example`
- Create: `server/src/test/kotlin/com/lestere/figurenote/server/e2e/FigureNoteE2ETest.kt`
- Modify: `README.md`
- Modify: `docs/dependency-compatibility.md`

- [ ] **Step 1: Add a failing end-to-end scenario**

The test starts PostgreSQL, initializes `schema.sql`, starts Vert.x on an ephemeral port, registers two users, creates and edits offline-equivalent sync operations, forces a revision conflict, verifies the private conflict behavior contract, publishes/unpublishes, and asserts public feed/profile/activity cannot reveal private data.

- [ ] **Step 2: Run the E2E test and verify failure**

Run: `./gradlew :server:test --tests '*FigureNoteE2ETest'`

Expected: FAIL until every route is installed and persistence mapping is complete.

- [ ] **Step 3: Complete Docker and environment setup**

Provide PostgreSQL 17 with a healthcheck and schema initialization. `.env.example` lists every required variable with non-secret sample values and documents PEM formatting without real credentials.

- [ ] **Step 4: Write the production README**

Document prerequisites, database initialization, RSA key generation, Google redirect URIs, platform run commands, browser cookie behavior, offline/sync/conflict semantics, library fallbacks, and all verification commands.

- [ ] **Step 5: Run the full verification matrix**

Run:

```bash
./gradlew :api-contract:allTests
./gradlew :server:test
./gradlew :shared:allTests
./gradlew :androidApp:assembleDebug
./gradlew :desktopApp:compileKotlin
./gradlew :webApp:wasmJsBrowserProductionWebpack
./gradlew :shared:linkDebugFrameworkIosSimulatorArm64
```

Expected: PASS. Record any environment-only limitation explicitly; do not convert it into a pass.

- [ ] **Step 6: Perform runtime visual and interaction smoke checks**

Launch Desktop and Wasm. Verify login, quick create, phone/wide responsive layouts, source/preview highlighting, glass performance, offline status, conflict recovery, public routing, heatmap, chart, light/dark, keyboard focus, and reduced motion.

- [ ] **Step 7: Run repository hygiene checks**

Run:

```bash
git diff --check
git status --short
```

Expected: no whitespace errors; only intentional project files remain.

- [ ] **Step 8: Commit final documentation and verification**

```bash
git add README.md docker-compose.yml .env.example docs server/src/test
git commit -m "docs: add setup and end-to-end verification"
```
