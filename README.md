# Figure Note

Figure Note 是一个轻量、离线优先的 Markdown 笔记应用。客户端使用 Kotlin Multiplatform + Compose Multiplatform 共享产品逻辑与 UI，覆盖 Android、iOS、Desktop（JVM）和 Web（Kotlin/Wasm）；服务端使用 Vert.x、Hibernate Reactive 与 PostgreSQL。

核心体验只有几件事：登录后立即创建默认私密的笔记，以 `#tag` 分组，在源码、代码高亮预览和分屏模式间切换；需要公开时再显式发布到公共时间线。活动页提供贡献热力图与趋势图。

## 功能与隐私边界

- 新笔记始终是 `PRIVATE`，首次保存不会自动发布。
- 发布是独立的同步操作，UI 会在公开 Markdown 内容前二次确认；取消发布后公共接口不再返回该笔记。
- 私密笔记、已删除笔记、刷新令牌、邮箱等账户信息不会出现在公共 feed、公开作者页或公开活动统计中。
- Markdown 单篇上限 512 KiB，标题最多 160 字符，每篇最多 20 个标签。
- 浏览器刷新令牌由服务端写入 `Secure + HttpOnly + SameSite=Lax` Cookie；原生端通过响应体接收刷新材料，并由平台 `SecureTokenStore` 适配器负责保存。
- 同步以 `revision` 做乐观并发控制，以签名 cursor 增量拉取。笔记冲突时以服务端版本为主，同时把本地版本保存为新的私密 `标题 (conflict)` 副本，避免静默覆盖；标签冲突采用服务端版本。被服务端拒绝的无效操作不会无限重试。

## 项目结构

| 目录 | 职责 |
| --- | --- |
| `shared/` | Compose UI、领域模型、Ktor 客户端、离线数据库 PI、outbox/sync、平台能力 PI |
| `api-contract/` | 客户端与服务端共享的 kotlinx.serialization API DTO |
| `androidApp/` | Android 应用入口 |
| `iosApp/` | iOS/Xcode 宿主与共享 framework 接入 |
| `desktopApp/` | JVM Desktop 应用入口与原生打包 |
| `webApp/` | Kotlin/Wasm 浏览器入口 |
| `server/` | Vert.x HTTP、鉴权、同步、公开 feed、活动统计与 Hibernate Reactive |
| `server/src/main/resources/schema.sql` | PostgreSQL 的唯一初始化 schema |

服务端只使用 Vert.x 作为 HTTP/异步运行时；Ktor 仅用于客户端网络层。服务端启动时会校验必需表和关键列，schema 不匹配时拒绝进入 ready 状态。

## 平台能力与降级策略

跨平台差异统一收口在 common 的 `PlatformCapabilities` 接口（PI）中，包括 `LocalDatabase`、`SecureTokenStore`、玻璃/模糊渲染、OAuth、分享、文件、网络与生命周期。实现规则是：

1. 能直接使用同一库的平台，在各自 source set 中实现同一个 PI。
2. 某平台不支持该库时，common UI 与业务代码不分叉；该平台改用原生 API 或受控 fallback 实现 PI。
3. 功能降级不改变数据与隐私语义。例如 Web/Wasm 不支持实时折射时，使用半透明描边而不是模拟高成本 blur；浏览器刷新令牌由 Cookie 管理，而不是暴露给 Kotlin/Wasm。

当前 Android、iOS、Desktop 启用 Liquid Glass/blur 能力；Web/Wasm 使用低成本玻璃 fallback。原生目标用 Room3 + Bundled SQLite 持久化 notes/tags/outbox/cursor，Web/Wasm 通过相同 `LocalDatabase` PI 用浏览器 `localStorage` 原子快照持久化。Okio 负责内容指纹，Ktor + kotlinx.serialization 负责网络协议，Store/Paging 适配缓存与分页；UI 使用 Voyager、Markdown Renderer、Compose Icons、Calendar heatmap、ComposeCharts、Coil、Cloudy 与 AndroidLiquidGlass。

原生刷新令牌通过同一个 `SecureTokenStore` PI 与业务代码隔离，但由平台安全能力分别实现：Android 用 Android Keystore 中不可导出的 AES-GCM 密钥加密后保存密文；iOS 用 Keychain 的 `AfterFirstUnlockThisDeviceOnly` generic password；Desktop 写入专用 credential 文件并强制 POSIX `0600/0700` 或 Windows owner-only ACL，绝不写入 Multiplatform Settings。Desktop 的安全边界是当前 OS 账户与文件系统权限（管理员仍可接管），高安全部署还应启用系统磁盘加密。Web/Wasm 从不读取刷新令牌，只使用服务端 HttpOnly Cookie。

## 本地启动

### 前置环境

- JDK 21（服务端编译目标为 JVM 17，Desktop 使用 JVM 21；Gradle toolchain 会选择对应版本）
- Docker Desktop 或兼容的 Docker Compose
- Android Studio + Android SDK 37（运行 Android 时）
- Xcode（运行 iOS 时，仅 macOS）
- OpenSSL（生成本地 RS256 密钥）

仓库自带 Gradle Wrapper，不需要全局安装 Gradle。

### 1. 准备环境变量与密钥

```bash
cp .env.example .env
mkdir -p .local/keys
openssl genpkey -algorithm RSA \
  -pkeyopt rsa_keygen_bits:3072 \
  -out .local/keys/jwt-private.pem
openssl pkey \
  -in .local/keys/jwt-private.pem \
  -pubout \
  -out .local/keys/jwt-public.pem
openssl rand -base64 48
```

把最后一条命令的结果写入 `.env` 的 `FIGURE_NOTE_CURSOR_HMAC_SECRET`。它必须至少包含 32 个 UTF-8 字节，生产环境必须使用独立随机值，不能复用数据库密码、Google secret 或 JWT 私钥。

`.env` 中 JWT 两项保存的是 PEM **内容**，不是文件路径。为了避免把多行 PEM 写入 dotenv，本地启动时先加载普通变量，再从文件覆盖这两项：

```bash
set -a
source .env
set +a
export FIGURE_NOTE_JWT_PRIVATE_KEY="$(<.local/keys/jwt-private.pem)"
export FIGURE_NOTE_JWT_PUBLIC_KEY="$(<.local/keys/jwt-public.pem)"
```

每个新终端都需要执行上面四行，或由 IDE Run Configuration 注入同等变量。不要提交 `.env`、`.local/keys` 或真实凭据。

### 2. 启动 PostgreSQL 17

```bash
docker compose up -d postgres
docker compose ps
```

Compose 会等待 `pg_isready` 健康检查，并在**首次创建数据卷**时把 `server/src/main/resources/schema.sql` 挂载为 `/docker-entrypoint-initdb.d/001-schema.sql` 执行。随后数据保存在命名卷 `figure-note-postgres-data`。

如果本地 schema 发生不兼容变更，并且确认可以删除本地数据，再显式重建：

```bash
docker compose down -v
docker compose up -d postgres
```

### 3. 启动 Vert.x 服务端

```bash
./gradlew :server:run
```

默认示例配置监听 `http://localhost:8088`：

```bash
curl http://localhost:8088/health/live
curl http://localhost:8088/health/ready
```

`live` 表示进程可响应；`ready` 还要求数据库连接和必需 schema 验证通过。

### 4. 运行客户端

四端共享 `shared` 中的 Compose UI，并已接入真实注册/登录、刷新、同步、公开 feed 与活动 API。Android debug 默认使用 `http://10.0.2.2:8088/v1`，iOS Debug Simulator 默认使用 `http://localhost:8088/v1`，通过 Gradle 启动 Desktop 时默认使用 `http://127.0.0.1:8088/v1`。这些明文地址只在显式标记的本机开发配置中有效，且 Ktor URL 校验器会拒绝 userinfo 欺骗，只接受 `localhost`、loopback 与 Android emulator host；原生生产配置缺少 API 地址、携带 URL 凭据或使用 HTTP 时会快速失败。Web/Wasm 使用同源 `/v1`，开发 Webpack 配置会代理到 `127.0.0.1:8088`，因此浏览器 HttpOnly Cookie 可正常随请求发送；生产部署也应把 `/v1` 反向代理到 Vert.x。

生产 API base 必须显式注入 HTTPS：

```bash
# Android：Gradle property 优先，也可使用 FIGURE_NOTE_API_BASE_URL 环境变量
./gradlew :androidApp:assembleRelease \
  -PfigureNote.apiBaseUrl=https://api.example.com/v1

# Desktop 分发包运行时（二选一）
FIGURE_NOTE_API_BASE_URL=https://api.example.com/v1 /path/to/figure-note
./gradlew -Dfigurenote.apiBaseUrl=https://api.example.com/v1 :desktopApp:run

# iOS：CI/xcodebuild setting 会展开到 Info.plist；也可写入已忽略的
# iosApp/Configuration/Local.xcconfig
xcodebuild -project iosApp/iosApp.xcodeproj \
  -scheme iosApp -configuration Release \
  FIGURE_NOTE_API_BASE_URL=https://api.example.com/v1
```

Android 通过 build variant 的 manifest placeholder 传值，release 强制关闭明文网络；iOS 通过 `Config.xcconfig` 与 `Info.plist` 传值，Release 默认留空；Desktop 只从环境变量或 JVM system property 读取生产地址，打包产物没有硬编码 localhost fallback。`FIGURE_NOTE_ALLOW_INSECURE_LOCAL_API=true` 仅用于直接运行 Desktop 的本机调试，而且即使开启也不会接受局域网或公网 HTTP 地址。

```bash
# Android APK；也可从 Android Studio 运行 androidApp
./gradlew :androidApp:assembleDebug

# Desktop
./gradlew :desktopApp:run

# Web / Kotlin Wasm（开发服务器通常位于 http://localhost:8080，/v1 自动代理）
./gradlew :webApp:wasmJsBrowserDevelopmentRun

# iOS 共享 framework
./gradlew :shared:linkDebugFrameworkIosSimulatorArm64
open iosApp/iosApp.xcodeproj
```

iOS 在 Xcode 中选择 simulator 后运行 `iosApp` scheme。真机、Android 真机或同网段设备不能使用 `localhost`，需要把 API base URL、CORS origin、公共 URL 和 Google 回调统一改成可达的 HTTPS 地址。

## Google OAuth 配置

在 Google Cloud Console 创建 OAuth 2.0 Web Client：

1. Authorized JavaScript origins 加入 Web 客户端实际 origin，例如 `http://localhost:8080`。
2. Authorized redirect URI 必须与 `FIGURE_NOTE_GOOGLE_REDIRECT_URI` 完全一致；示例为 `http://localhost:8088/v1/auth/google/callback`。
3. 把 Client ID/Secret 写入 `.env`。
4. `FIGURE_NOTE_ALLOWED_ORIGINS` 只允许明确列出的 HTTP(S) origin，不接受路径、查询、fragment 或通配符；启用浏览器 Cookie 时请求必须携带 credentials。
5. OAuth 完成后的 `returnUri` 还会经过服务端 allowlist 校验。`FIGURE_NOTE_ALLOWED_ORIGINS` 与 `FIGURE_NOTE_PUBLIC_WEB_URL` 的 origin 会自动进入 allowlist；原生宿主使用的 `figurenote://` deep link 必须通过 `FIGURE_NOTE_OAUTH_RETURN_URIS` 显式加入，不能接受任意回跳 URI。

不使用 Google 登录时，服务端仍要求这三个配置项以保持配置完整性；可以在纯本地密码登录环境中使用专门的非生产占位凭据，但不要把占位值部署到公网。

## 环境变量

| 变量 | 必需 | 默认值 | 说明 |
| --- | --- | --- | --- |
| `FIGURE_NOTE_HTTP_HOST` | 否 | `0.0.0.0` | Vert.x 监听地址 |
| `FIGURE_NOTE_HTTP_PORT` | 否 | `8080` | Vert.x 监听端口；示例 `.env` 用 `8088` 避免与 Wasm 冲突 |
| `FIGURE_NOTE_DATABASE_URL` | 是 | — | `postgresql://host:port/database` 或带 `jdbc:` 前缀；凭据必须分开配置，URL 中禁止 userinfo |
| `FIGURE_NOTE_DATABASE_USER` | 是 | — | PostgreSQL 用户；Compose 同时用它初始化本地实例 |
| `FIGURE_NOTE_DATABASE_PASSWORD` | 是 | — | PostgreSQL 密码；生产环境必须替换 |
| `FIGURE_NOTE_JWT_PRIVATE_KEY` | 是 | — | PKCS#8 PEM 内容，用于 RS256 签名 |
| `FIGURE_NOTE_JWT_PUBLIC_KEY` | 是 | — | Public Key PEM 内容，用于 RS256 验签 |
| `FIGURE_NOTE_CURSOR_HMAC_SECRET` | 是 | — | 同时签名同步与公开 feed cursor，至少 32 UTF-8 字节 |
| `FIGURE_NOTE_ALLOWED_ORIGINS` | 是 | — | 逗号分隔的精确 HTTP(S) origins，例如 `http://localhost:8080` |
| `FIGURE_NOTE_PUBLIC_WEB_URL` | 是 | — | 公开 Web 根 URL，也用于 OAuth 安全回跳范围 |
| `FIGURE_NOTE_OAUTH_RETURN_URIS` | 否 | Web origins + public origin | 额外允许的 OAuth 完成 URI，逗号分隔；用于 `figurenote://auth` 等原生 deep link，禁止凭据和 fragment |
| `FIGURE_NOTE_GOOGLE_CLIENT_ID` | 是 | — | Google OAuth Client ID |
| `FIGURE_NOTE_GOOGLE_CLIENT_SECRET` | 是 | — | Google OAuth Client Secret，只存在服务端 |
| `FIGURE_NOTE_GOOGLE_REDIRECT_URI` | 是 | — | Google 回调绝对 HTTP(S) URL，不允许 fragment |
| `FIGURE_NOTE_ACCESS_TOKEN_MINUTES` | 否 | `15` | access token 有效分钟数，必须为正整数 |
| `FIGURE_NOTE_REFRESH_TOKEN_DAYS` | 否 | `30` | refresh session 有效天数，必须为正整数 |

配置在启动时严格校验，缺失、空值、非法 URL、越界端口或过短 HMAC secret 会使服务端快速失败。日志中的配置对象不会输出数据库凭据、JWT、HMAC 或 Google secret。

## 构建与验证

常用的独立验证命令：

```bash
./gradlew :api-contract:allTests
./gradlew :shared:jvmTest
./gradlew :server:test
./gradlew :androidApp:assembleDebug
./gradlew :desktopApp:compileKotlin
./gradlew :webApp:wasmJsBrowserProductionWebpack
./gradlew :shared:linkDebugFrameworkIosSimulatorArm64
```

服务端集成测试使用 Testcontainers，需要可用的 Docker daemon。Web 生产产物位于 `webApp/build/kotlin-webpack/wasmJs/productionExecutable/`，Android debug APK 位于 `androidApp/build/outputs/apk/debug/`。

依赖的目标支持情况与实际编译证据见 `docs/dependency-compatibility.md`；产品决策与实现计划见 `docs/superpowers/`。
