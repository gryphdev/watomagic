# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Project Mission

**Watomagic** is a fork of [Watomatic](https://github.com/adeekshith/watomatic) with ONE PRIMARY GOAL:

**Add downloadable JavaScript bot functionality (`bot.js`) while maintaining 100% compatibility with upstream Watomatic updates.**

### Core Requirements
1. **Upstream Compatibility**: Must be able to merge Watomatic updates without conflicts
2. **GUI Required**: Bot configuration must have a graphical interface
3. **Respect Watomatic Architecture**: Don't break existing patterns
4. **DRY/KISS Principles**: Simple, efficient, synthetic code with visual documentation
5. **Bot Capability**: JavaScript bots must be able to implement custom logic and communicate with external APIs

### Project Philosophy
- **Simplicity over complexity**: Fewer features done well > many features done poorly
- **Maintainability first**: Code should be self-documenting and easy to understand
- **Minimal invasiveness**: Keep changes to upstream code minimal and isolated

## Build Commands

### Building the Project
```bash
# Build debug APK
./gradlew assembleDebug

# Build release APK (unsigned) for Default flavor (F-Droid variant)
./gradlew assembleDefaultRelease

# Build release APK for GooglePlay flavor
./gradlew assembleGooglePlayRelease

# Build all variants
./gradlew build
```

### Testing
```bash
# Run all unit tests
./gradlew test

# Run unit tests with coverage
./gradlew testDebugUnitTest --info

# Run instrumented tests (requires connected device/emulator)
./gradlew connectedAndroidTest

# Run specific test class
./gradlew test --tests com.parishod.watomatic.model.utils.AppUtilsTest
```

### Code Quality
```bash
# Run lint checks
./gradlew lint

# Run lint for specific flavor
./gradlew lintDefaultRelease
./gradlew lintGooglePlayRelease

# Clean build
./gradlew clean
```

### Development
```bash
# List all available tasks
./gradlew tasks

# Install debug APK on connected device
./gradlew installDebug

# Uninstall from device
adb uninstall com.parishod.watomagic
```

## Architecture Overview

### The Strategy Pattern Solution

To maintain upstream compatibility, we use the **Strategy Pattern** for reply generation. This isolates BotJS code from Watomatic core:

```
Incoming Notification → NotificationService (Watomatic)
    ↓
ReplyProviderFactory (NEW - minimal bridge)
    ├─ StaticReplyProvider (Watomatic logic extracted)
    ├─ OpenAIReplyProvider (Watomatic logic extracted)
    └─ BotJsReplyProvider (NEW - our addition)
         ↓
    BotJsEngine (NEW - Rhino sandbox)
         ↓
    User's bot.js script
```

### Why This Architecture?

**Upstream Compatibility**: Only ~20 lines changed in `NotificationService.sendReply()` - all BotJS code lives in separate packages that upstream doesn't touch.

**Original Watomatic Code** (~150 lines in sendReply):
```java
private void sendReply(StatusBarNotification sbn) {
    // 150+ lines of OpenAI logic, static replies, etc.
    // Hard to maintain, impossible to extend without conflicts
}
```

**Our Refactored Approach** (~20 lines):
```java
private void sendReply(StatusBarNotification sbn) {
    // Extract notification data
    // Select provider (Factory Pattern)
    // Execute with callback
    // Send reply, skip, or fallback
}
```

All complexity moved to **isolated providers** in the `com.parishod.watomagic` package.

### Package Structure

```
com.parishod.watomagic/          # ALL new BotJS code (isolated from upstream)
├── replyproviders/              # Strategy pattern for reply generation
│   ├── ReplyProvider.java       # Interface
│   ├── ReplyProviderFactory.java # Selector (✅ integrated BotJsReplyProvider)
│   ├── StaticReplyProvider.java  # Watomatic static replies (extracted)
│   ├── OpenAIReplyProvider.java  # Watomatic OpenAI (extracted)
│   ├── BotJsReplyProvider.java  # ✅ NEW: Bot execution provider (per-chat serialized)
│   ├── KeyedSerialExecutor.java  # Per-chat ordering over a 4-thread pool
│   └── model/NotificationData.java
├── botjs/                       # Rhino runtime + management
│   ├── BotJsEngine.java         # JavaScript executor
│   ├── BotAndroidAPI.java       # APIs exposed to bots
│   ├── BotValidator.java        # Security validation
│   ├── TimeoutExecutor.java     # 20s timeout enforcement (19.5s instruction deadline)
│   ├── RateLimiter.java         # 100 exec/min limit
│   ├── BotRepository.java       # ✅ NEW: Download/update system (268 lines)
│   ├── AttachmentPolicy.java    # ✅ NEW: MIME/limits/filename/Base64 policy
│   ├── AttachmentExtractor.java # ✅ NEW: Notification attachment extraction
│   ├── WhatsAppStorageDiscovery.java # ✅ NEW: Bounded SAF tree discovery
│   ├── WhatsAppMediaResolver.java    # ✅ NEW: Latest media by timestamp/kind
│   └── BotExecutionException.java
├── activity/botconfig/          # ✅ NEW: Bot configuration UI
│   └── BotConfigActivity.kt     # Material 3 GUI (219 lines)
├── workers/                     # ✅ NEW: Background tasks
│   ├── BotUpdateWorker.java     # Auto-update every 6h (96 lines)
│   └── AttachmentCleanupWorker.java # Cache cleanup every 6h (TTL 24h, 200 MB)

com.parishod.watomatic/          # ORIGINAL Watomatic code (preserve compatibility)
├── service/NotificationService  # Modified minimally (~20 lines)
├── model/preferences/           # ✅ Extended: +8 BotJS methods (53 lines added)
│   └── PreferencesManager.java
├── fragment/SettingsFragment    # ✅ Modified: +14 lines for BotConfig entry
└── ... (rest unchanged)
```

## BotJS Implementation Status

### Current State (2026-12-02) - ✅ COMPLETE
- ✅ Strategy Pattern architecture implemented
- ✅ **Multi-type attachments** - image, PDF/TXT and audio from notifications, plus WhatsApp SAF media for placeholders
- ✅ **Hardened bot runtime** - Rhino `ClassShutter`, instruction deadline, sync HTTP with real timeouts and response cap
- ✅ TypeScript definitions for bot developers (`bot-types.d.ts`)
- ✅ Example bot with real-world patterns (`example-bot.js`)
- ✅ Rhino runtime scaffolding (engine, APIs, validators)
- ✅ **BotJsReplyProvider fully integrated** (commit 745fd66)
- ✅ **GUI implemented** - Material 3 BotConfigActivity (commit 745fd66)
- ✅ **Download/update system implemented** - BotRepository + BotUpdateWorker (commit 745fd66)
- ✅ **Auto-updates** - WorkManager scheduled every 6 hours
- ✅ **SHA-256 validation** - Optional hash verification on download
- ✅ **Import verification** - Automated script for checking imports (commit fff410c)
- ✅ **Compilation successful** - All components compile without errors

### What Bots Can Do

Bots receive notifications and return actions (ES5 syntax for Rhino compatibility):

```javascript
// bot.js - User's custom logic (ES5)
function processNotification(notification) {
    // notification = { appPackage, title, body, timestamp, isGroup, ... }

    // Example: Call external API (synchronous in Rhino)
    var response = Android.httpRequest({
        url: 'https://api.example.com/classify',
        method: 'POST',
        headers: { 'Authorization': 'Bearer KEY' },
        body: JSON.stringify({ message: notification.body })
    });

    var data = JSON.parse(response);

    // Return action: REPLY, DISMISS, KEEP, or SNOOZE (skip = no reply, no fallback)
    return {
        action: 'REPLY',
        replyText: data.suggestedReply
    };
}
```

**Important**: Rhino supports ES5 fully, ES6 partially. No `async/await` support - all operations are synchronous.

**Action semantics**: `notification.body` is extracted from `EXTRA_BIG_TEXT` → last MessagingStyle/`EXTRA_MESSAGES` message → `EXTRA_TEXT`, preserving line breaks. `REPLY` with non-blank `replyText` sends text (line breaks preserved, safely truncated to 2000 chars with `…`; empty text is not sent). `KEEP`, `DISMISS`, `SNOOZE`, and `REPLY` without usable text (missing/`null`/empty/blank) are skips: no response and no fallback. Real failures (timeout, exception, rate limit, unknown action, invalid JSON) use the safe fallback in direct chats and stay silent in groups.

### Bot APIs (Android object)
- `Android.log(level, message)` - Logging to Logcat
- `Android.storageGet/Set/Remove/Keys()` - Persistent key-value storage
- `Android.httpRequest(options)` - **Synchronous** HTTP/HTTPS (`https` + public host only, max 3 revalidated redirects, 1 MB response cap; connect 10 s / read 30 s / write 15 s)
- `Android.getCurrentTime()` - Timestamp for rate limiting
- `Android.getAppName(packageName)` - Friendly app names
- `Android.getenv(key)` - Environment variables configured in BotConfig
- `Android.getAttachmentPath(id)`, `readAttachmentAsBase64(id)`, `getAttachmentThumbnail(id)`, `getAttachmentInfo(id)`, `listAttachments()` - Attachments of the **current** notification only
- `Android.uploadAttachment(url, id, field?, headers?)` - Streaming `multipart/form-data`; returns JSON `{status, body?}` or `{status: 0, error}`
- `Android.hasWhatsAppMediaAccess()`, `validateWhatsAppMediaAccess()`, `getWhatsAppStorageInfo()`, `readLatestWhatsAppMedia(ts, kind?)`, `readLatestWhatsAppMediaInfo(ts, kind?)` - WhatsApp SAF media for placeholders (`IMAGE`, `DOCUMENT`, `AUDIO` only)

Attachment limits: image 5 MB, document 20 MB, audio 16 MB, Base64 8 MB default (20 MB max), minimum 1 MB. `VIDEO` and `OTHER` are rejected.

All APIs are exposed via Rhino's `FunctionObject` and custom `ScriptableObject` for seamless Java↔JS interoperability. Each method is explicitly wrapped to ensure proper function exposure in JavaScript. JSON-returning helpers return **strings** (call `JSON.parse`).

### Bot Security
- **Timeout**: 20 s hard limit; the Rhino instruction observer aborts at ~19.5 s
- **Size limit**: 100 KB max
- **Sandbox**: no Java classes (`ClassShutter` denies everything; no `Packages`/`java`/`javax`/`getClass`/`importPackage`), no `eval()`, no dangerous patterns
- **No direct filesystem for the bot**: the app reads attachments and WhatsApp SAF media itself and exposes them only through the attachment APIs above
- **HTTPS only**: All network requests must be secure and target public hosts
- **Rate limiting**: 100 executions per minute (bot execution), 30/min in groups
- **Download rate limiting**: 3 minutes between downloads of different bots (bypassed for same URL updates)
- **ES5/partial ES6**: no `async/await`; all APIs are synchronous

## Key Design Decisions

### 1. Minimal Upstream Modifications
**Files Modified in Watomatic Code**:
- `NotificationService.sendReply()`: ~20 line refactor (was 150+ lines)
- `PreferencesManager`: Add BotJS preference keys
- Future: Add BotConfig activity entry in settings

**Everything Else**: New code in `com.parishod.watomagic` package (zero conflicts).

### 2. Rhino Over QuickJS/V8
- **Size**: ~1.5 MB (lightweight)
- **ES5 + ES6 partial**: Stable compatibility
- **Java↔JS interop**: Full bidirectional communication via `FunctionObject` and custom `ScriptableObject` wrappers
- **Maintained**: Mozilla/community support
- **Migration**: Replaced QuickJS 0.9.2 which lacked Java interoperability
- **Dependency**: `app/build.gradle.kts` uses `org.mozilla:rhino:1.7.15`
- **API Exposure**: Methods are explicitly exposed using `FunctionObject` to ensure proper JavaScript function binding

### 3. No Over-Engineering
Focus on essentials (avoid over-engineering optional features):
- ✅ Bot execution (processNotification → BotResponse)
- ✅ HTTP API calls (Android.httpRequest)
- ✅ Persistent storage (Android.storage*)
- ✅ GUI for bot configuration
- ✅ Basic security (timeout, validation, HTTPS)
- ❓ Auto-updates, marketplace, advanced features → Future/optional

### 4. GUI Design Philosophy
- **Material 3 design** (matches Watomatic)
- **Simple cards**: Enable/disable, URL input, bot info, test button
- **Integrated in settings**: Natural extension of existing UI
- **Clear feedback**: Success/error states, progress indicators

## Development Guidelines

### When Adding BotJS Features

1. **Check upstream impact**: Will this conflict with Watomatic updates?
2. **Isolate in watomagic package**: Keep separation clean
3. **Follow KISS**: Simplest solution that works
4. **Document visually**: Code should be self-explanatory
5. **Test fallback**: What happens if bot fails? (Answer: real failures use the safe fallback in direct chats and stay silent in groups; skips never fall back)

### Code Style Principles

✅ **DO**:
```java
// Clear, self-documenting code
public class BotJsEngine {
    private static final int TIMEOUT_MS = 20000;

    public String executeBot(String jsCode, String notificationJson) {
        // Execute with timeout, return response JSON
    }
}
```

❌ **DON'T**:
```java
// Over-abstracted, hard to follow
public class AbstractBotExecutionStrategyFactoryBuilder {
    private AbstractBotExecutionStrategyFactoryBuilder() {}
    // ...10 layers of indirection...
}
```

### Testing Strategy
- **Unit tests**: For all providers, validators, utilities
- **Mock external deps**: Rhino, HTTP, OpenAI
- **Integration test**: Full flow (notification → bot → reply)
- **Target**: >75% coverage for BotJS code

### Merging Upstream Watomatic

```bash
# Setup (one time)
git remote add upstream https://github.com/adeekshith/watomatic.git

# Regular sync
git fetch upstream
git checkout main
git merge upstream/main

# Conflicts should be minimal:
# - NotificationService.sendReply(): Keep our ~20 line version
# - PreferencesManager: Keep both their keys and our BotJS keys
# - Build files: Keep our Rhino dependency
```

## Important Files

### Documentation
- `docs/ARCHITECTURE.md` - Technical architecture
- `docs/GITHUB_ACTIONS_MIGRATION.md` - CI/CD with GitHub Actions
- `docs/BOT_DEVELOPMENT_GUIDE.md` - How to write bots
- `docs/BOT_API_REFERENCE.md` - Bot API contract

### Bot Assets
- `app/src/main/assets/bot-types.d.ts` - TypeScript definitions
- `app/src/main/assets/example-bot.js` - Reference implementation

### Configuration
- `app/build.gradle.kts` - Dependencies (Rhino on line 114)
- `codemagic.yaml` - CI/CD pipeline
- `gradle.properties` - Gradle configuration

### Core Implementation
- `app/src/main/java/com/parishod/watomatic/service/NotificationService.java` - Entry point
- `app/src/main/java/com/parishod/watomagic/replyproviders/` - Strategy pattern
- `app/src/main/java/com/parishod/watomagic/botjs/BotJsEngine.java` - Rhino runtime (189 lines)
- `MIGRATION_QUICKJS_TO_RHINO.md` - Complete migration documentation

## Implementation Complete ✅

All core features have been implemented and migrated to Rhino as of 2026-12-02:

1. ✅ **BotJsEngine connected** - Runtime fully functional
2. ✅ **BotJsReplyProvider created** - Bot execution integrated into notification flow
3. ✅ **GUI built** - Material 3 BotConfigActivity with complete bot management
4. ✅ **BotRepository implemented** - Download from HTTPS, SHA-256 validation, metadata
5. ✅ **Auto-updates** - WorkManager scheduling, background updates
6. ✅ **Error handling** - Comprehensive error messages, user feedback, edge cases covered
7. ✅ **Import verification** - Automated script (`scripts/check_imports.sh`)

### What's Working Now

- **Download bots** from any HTTPS URL with optional SHA-256 validation
- **Execute bots** automatically on incoming notifications
- **Read attachments** (image, PDF/TXT, audio) from notifications and WhatsApp SAF placeholders, with per-type limits and streaming multipart upload
- **Auto-update** bots every 6 hours (configurable)
- **GUI configuration** - Enable/disable, set URL, view bot info, test execution
- **Secure sandbox** - 20s timeout (19.5s instruction deadline), size limits, HTTPS-only, rate limiting (100 exec/min, 3 min between downloads)
- **Persistent storage** - Bot metadata (URL, hash, timestamp)
- **Fallback system** - Real failures use the safe fallback (configured static reply or `bot_fallback_message`) in direct chats and stay silent in groups; `KEEP`/`DISMISS`/`SNOOZE`/blank `REPLY` skip without fallback

### Next Steps (Optional Enhancements)

1. **Testing** - Add comprehensive unit + integration tests
2. **Bot marketplace** - Curated list of verified bots
3. **Advanced GUI** - Bot logs viewer, performance metrics
4. **Enhanced validation** - More security checks, signature verification
5. **Documentation** - User guide for non-technical users

## Critical Reminders

- ⚠️ **Always test upstream merge compatibility**
- ⚠️ **GUI is mandatory, not optional**
- ⚠️ **Simplicity > Features**
- ⚠️ **Code must be visually documented (clear variable names, structure)**
- ⚠️ **DRY/KISS > Clever abstractions**
- ⚠️ **When in doubt, check what Watomatic does and follow that pattern**

## Dependencies

### Android & Kotlin
- Kotlin 2.1.0
- Android SDK: minSdk=24, targetSdk=35, compileSdk=35
- Java 17

### Core Libraries (Already in Watomatic)
- AndroidX (AppCompat, Material, ConstraintLayout, etc.)
- Room Database
- Retrofit + OkHttp (reuse for bot downloads!)
- Gson (JSON parsing)
- WorkManager (for auto-updates if implemented)

### BotJS Addition
- **Mozilla Rhino 1.7.15** - JavaScript engine (~1.5 MB added to APK)
  - Full Java↔JS interoperability
  - ES5 + partial ES6 support
  - Synchronous operations (no async/await)

### Build Flavors
- **Default**: F-Droid variant (`com.parishod.watomagic`)
- **GooglePlay**: Google Play variant (`com.parishod.atomatic`) with Firebase

## Project Context

This is a **fork with a specific mission**: Add JavaScript bot capability to Watomatic while staying mergeable with upstream. The extensive documentation in `docs/` was created during planning - use it as reference but don't feel obligated to implement every detail. **Pragmatism over perfectionism.**

## Upstream test notes (from upstream CLAUDE.md)

### Generating a coverage report (unit tests)

```bash
./gradlew jacocoUnitTestReport
```

HTML: `app/build/reports/jacoco/jacocoUnitTestReport/html/index.html`
XML: `app/build/reports/jacoco/jacocoUnitTestReport/jacocoUnitTestReport.xml`

JaCoCo's overall project number is low because it includes Activities, Fragments and
Services that cannot be unit-tested, and Robolectric's sandbox class loader strips the
offline-instrumentation probes. Treat the number as a regression guard, not a target.

### Test architecture

| Test type | Runner | Location | Use for |
|---|---|---|---|
| Unit (JVM) | JUnit4 | `src/test/` | Pure logic, no Android |
| Unit (Android) | Robolectric | `src/test/` | Classes that need Context, SharedPreferences, etc. |
| Instrumentation | AndroidJUnit4 | `src/androidTest/` | Real device: UI, Keystore, etc. |

**Test isolation:** `PreferencesManager` and `CustomRepliesData` are singletons. Both expose
`@VisibleForTesting resetInstance()` methods. Tests call these in `@Before`/`@After` and also
clear SharedPreferences directly to guarantee a fresh state.

**Robolectric config:** All Robolectric test classes use `@Config(sdk = [28])` to avoid
resource-resolution failures with newer SDK levels.

### Dependencies (key test libs)

| Library | Version | Purpose |
|---|---|---|
| `junit` | 4.13.2 | Test runner and assertions |
| `robolectric` | 4.18.1 | Android JVM testing |
| `mockito-kotlin` | 5.4.0 | Kotlin-idiomatic mocking |
| `androidx.test.core` | 1.7.0 | `ApplicationProvider.getApplicationContext()` |
| `espresso-core` | 3.6.1 | Instrumentation UI assertions |

### Common issues

**`JAVA_HOME` not found / `java: command not found`**
```bash
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
```

**`Resources$NotFoundException` in Robolectric tests**
- All Robolectric test classes must have `@Config(sdk = [28])`.
- Production code (`PreferencesManager`, `CustomRepliesData`) wraps `getString(R.string.*)`
  calls in try-catch and falls back to hardcoded defaults when resources are unavailable.

**`NoClassDefFoundError` / `ExceptionInInitializerError` for `KeyGenParameterSpec`**
- The Android Keystore hardware is unavailable in JVM test environments.
- `PreferencesManager` catches both `Exception` and `Error` when initializing
  `EncryptedSharedPreferences`, falling back to `_encryptedSharedPrefs = null`.

**Tests passing locally but not in CI**
- Ensure the CI image has Android SDK with API 28 platform installed.
- Use the `Default` flavor for CI (`testDefaultDebugUnitTest`), not `GooglePlay`
  (which requires `google-services.json`).
