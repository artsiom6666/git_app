# PR Workspace (Android)

A native Android pull-request workspace for **GitHub Cloud** and **Bitbucket Cloud**, with **no application backend**. Each added token becomes an independent local workspace; the app aggregates review work across workspaces directly against the providers.

This repository implements the contract in [`docs/ANDROID_PR_APP_MVP_HANDOFF.md`](docs/ANDROID_PR_APP_MVP_HANDOFF.md). Read [`docs/OWNER_CONFIGURATION.md`](docs/OWNER_CONFIGURATION.md) before cutting the first public release.

## Status summary

All MVP source phases (0–6) and local verification (Phase 7 checks that do not require live user tokens or production signing secrets) are implemented in this codebase. See [Verification performed](#verification-performed) and [Checks not yet performed](#checks-not-yet-performed-owner-input-needed) for exact evidence and gaps — nothing below is assumed from planning.

## Selected stack and versions

Versions selected from real, verified stable releases and compiled/verified locally on macOS arm64 (Apple Silicon) with Zulu JDK 21.0.12:

| Component | Version |
|---|---|
| Gradle wrapper | **8.13** (`distributionSha256Sum` pinned) |
| Android Gradle Plugin (AGP) | **8.11.2** (minimum Gradle 8.13) |
| Kotlin / Compose compiler plugin | **2.1.21** / `org.jetbrains.kotlin.plugin.compose` **2.1.21** |
| KSP | **2.1.21-2.0.2** |
| compileSdk / targetSdk | **36** (`android-36` platform) |
| minSdk | **26** |
| Build tools | **35.0.0** |
| JVM bytecode target | **Java 17** (Gradle runs on **JDK 21**) |
| Jetpack Compose BOM | **2025.06.01** (Material 3, `material-icons-extended`, Navigation Compose **2.8.9**) |
| Hilt / Hilt Navigation Compose / Hilt Work | **2.56.2** / **1.2.0** / **1.2.0** |
| Room | **2.7.2** (schema exported to `app/schemas`) |
| Retrofit / kotlinx-serialization converter / OkHttp | **2.11.0** / **2.11.0** / **4.12.0** |
| kotlinx-serialization-json / coroutines | **1.8.1** / **1.10.2** |
| Lifecycle (`viewmodel`, `runtime-compose`) | **2.8.7** |
| WorkManager / Paging 3 / DataStore Preferences | **2.10.1** / **3.3.6** / **1.1.7** |
| Coil Compose | **2.7.0** |
| CommonMark (Markdown AST only, no WebView) | **0.24.0** |
| Lint / tests | Android lint `lintDebug` (0 errors), JUnit 4.13.2, MockWebServer 4.12.0, Turbine 1.2.0, AndroidX Test / Compose UI Test |

AGP 8.11.2 + Gradle 8.13 + Kotlin 2.1.21 were chosen over AGP 9.x deliberately: AGP 9 introduces built-in-Kotlin DSL changes, while this combination is fully compatible with the installed JDK 21, Room KSP2, Hilt, and Compose compiler plugin, and builds warning-clean for errors in lint. Android lint's informational newer-version warnings remain visible in `lint-results-debug.html`.

## Package boundaries

Single application module `:app` (`namespace` / `applicationId` default `com.prworkspace.app`, debug suffix `.debug`):

- `core/model` — normalized domain models (`Workspace`, `PullRequestSummary`, `ProviderCapabilities`, diff/comment/review models) and enums.
- `core/common` — `Clock`, `Redactor` (token/query/header/signed-URL redaction + registered-secret scrubbing), `OperationState` machine, `ProviderException` HTTP mapping.
- `core/security` — `KeystoreTokenCipher` (AES-256/GCM, `AndroidKeyStore` non-exportable key) and `TokenVault` (private Room storage of encrypted blobs, plaintext wiped after use).
- `core/update` — release metadata/tag/version rules, SHA-256 verification, safe-HTTPS download with strict byte limits, `PackageInstaller.Session` installer and BAL-safe `PackageInstallerResultActivity`.
- `data/local` — Room database (`version = 1`, cascading foreign keys from `workspaces.id`) and DataStore `PreferenceStore` (non-secret settings).
- `data/remote` — `SafeAuthInterceptor` (HTTPS + allowlisted hosts only; loopback HTTP only for tests), rate-limit/`Retry-After` retry for idempotent GETs only, non-retrying mutations, `DiffDiskCache` (keyed by base/head SHA), `ProviderSessionManager`.
- `data/github` — GitHub REST DTOs/API, GraphQL search & `markPullRequestReadyForReview` adapter, REST search fallback with non-blocking review enrichment.
- `data/bitbucket` — Bitbucket Cloud DTOs/API (verified against Atlassian's OpenAPI spec), Basic/Bearer auth, `/mergeability/checks`, `/diffstat`, per-path `/diff/{spec}`, async merge 202 + task-status polling.
- `data/repository` — `WorkspaceRepository` and `PrRepository` (offline-first Room cache, summary merge preserving review/conflict state unless head SHA changes, pruning only on clean full sync, draft and async-task persistence).
- `domain/workspace` — add GitHub / Bitbucket workspace, explicit token replacement, remove workspace use cases.
- `domain/pr` — `GitHostingProvider` interface, `PrQueueClassifier`, `ReviewStateCalculator`, `PrSummaryMerger`, streaming `DiffEngine` + `SessionDiffBudget`, `PrActionUseCases` (`OperationState` state machine).
- `feature/home`, `feature/prdetail`, `feature/createpr`, `feature/settings` — MVVM `StateFlow` ViewModels and Material 3 Compose screens.
- `worker` — optional bounded WorkManager periodic refresh (disabled by default, toggled in Settings).

## Product rules preserved

- **One token = one new local workspace (random UUID primary key).** Never a token/hash/prefix primary key. Token replacement only via explicit **Replace token** (same UUID, credentials replaced, cached queues cleared for new identity). Removing a workspace requires confirmation and cascades credentials, cached PRs, comments, reviews, repositories, and sync state in Room, and deletes drafts, async task rows, and diff caches.
- **Identity comparison by stable IDs only:** GitHub numeric `user.id` (`databaseId`), Bitbucket account `uuid`. Never display names or emails.
- **Exact priority order on both Home and Workspace screens:**
  1. **Needs attention** — open PR authored by `workspace.accountId` with at least one current unresolved requested change (superseded by later approval or dismissal; `COMMENTED` reviews do not clear `CHANGES_REQUESTED`).
  2. **Assigned to me** — open PR where the user is a requested reviewer or assignee.
  3. **My open PRs** — remaining open PRs authored by the user.
  Deduplicated by `(workspaceId, repositoryId, prId)` by first matching priority, sorted by provider `updatedAt` descending inside each section. Section headers render even when empty.
- **Failure isolation:** one expired/failing token marks only that workspace `TOKEN_EXPIRED` / `NO_PERMISSION` / `OFFLINE` / `STALE` and never blocks other workspaces or clears cached PRs. UI renders cached data first, then refreshes.
- **Create PR & conflict preview:**
  - **Preview changes** runs read-only `compare` (GitHub three-dot compare, Bitbucket commit-range diffstat `topic=true`) and **never** creates a PR.
  - **Create draft & check conflicts** explicitly explains a visible draft PR will be created, creates a draft (`draft: true`), and polls mergeability with bounded backoff.
  - Never shows "no conflicts" while `CHECKING`, `PENDING`, or `UNKNOWN` — Bitbucket `/mergeability/checks` `UNKNOWN` maps to `MergeabilityState.UNKNOWN`, git-clean + rule blockers maps to `BLOCKED`.
  - **Open pull request** publishes (`markPullRequestReadyForReview` GraphQL on GitHub, `draft: false` update on Bitbucket); publishing when `CONFLICTED` requires explicit checkbox acknowledgment.
  - **Cancel draft** requires confirmation and explains the provider closes (GitHub `state: closed`) or declines (Bitbucket `/decline`) — providers cannot erase PR history.

## Provider limitations and fallbacks visible to users

- **Bitbucket branch sync ("Sync now"):** Bitbucket Cloud has no documented public PR branch-sync REST equivalent. The app never fakes an API call: **Update branch** shows `canUpdateBranchInApp = false` and a clearly labeled **Sync now** action that opens the PR page on Bitbucket with instructions to use Bitbucket's native **Sync now** button in the web UI.
- **GitHub Checks API with fine-grained PATs:** per GitHub's fine-grained PAT limitation, the app uses commit combined-status (`/commits/{sha}/status`), PR `mergeable`/`mergeable_state`, and mergeability polling — `supportsFullChecks = false`. Commit status fetch failures degrade gracefully to `UNKNOWN` without breaking PR details.
- **GitHub 3,000-file list cap:** file pages load 100 at a time; reaching page 30 full marks `isListTruncatedByProvider = true` with an explicit "not complete" banner and "Open in GitHub" link. Never claims completeness when truncated.
- **GitHub compare cap:** compare API returns up to 300 files / 250 commits; preview flags `filesTruncated` and notes when limits are reached.
- **Bitbucket sync discovery:** Assigned and Authored queues sync in parallel through one shared provider fan-out limiter (8 concurrent repo requests, OkHttp `maxRequestsPerHost = 16`). **All open PRs** items are not fetched at app open or during routine workspace syncs: the section header fetches only a provider-reported total count (Bitbucket workspace `/pullrequests` `size` with `pagelen=1`, GitHub Search `issueCount`/`total_count` with `per_page=1`), and All open PR pages load lazily when the user expands the section (and on manual refresh/load-more while expanded). Inline review comments appear in the Conversation timeline grouped into threads with file/line context and diff-hunk preview, can be opened directly into the file diff at their anchored line, and have a confirmed **Close PR** action on open PR details. Repository pages are cached for 60s across queues and sorted by `-updated_on`. Assigned scans in batches of 16 repos (up to 4 batches / one bounded cursor step on Home) with BBQL `reviewers.uuid` filter; on the first HTTP 400 the fallback to client-side filtering is remembered for the session so remaining repos do not repeat failing requests. List calls omit full descriptions and (except for Authored, which needs `participants` for requested-changes state) expensive `participants` expansion; `SafeAuthInterceptor` caches the resolved `Authorization` header per session. Opening a workspace within 45s of a successful Home sync renders cached Room data without an immediate duplicate full scan. Bitbucket queues exclude draft PRs (`draft = false` BBQL filter with memoized 400 fallback plus client-side `!isDraft` guards, and cached Bitbucket draft rows are purged from Room at sync start); queue list mapping and classification run on `Dispatchers.Default`.
- **Bitbucket workspace access tokens (secondary):** supported alongside personal API tokens (Basic with Atlassian email + API token). Access-token mode uses Bearer auth and clearly labels that comments/reviews/merges are attributed to the access-token identity, not a human.
- **Inline comments:** mapped by provider line/side from parsed hunk headers — GitHub `commit_id` + `path` + `line` + `side` (`RIGHT`/`LEFT`), Bitbucket `inline.path` + `to` (new) or `from` (old) — never by visible list indices. Disabled on truncated lines and incomplete/truncated hunks. All file inline comments also appear below the diff if their anchor is outside shown hunks or outdated.

## Large-diff design

- File metadata loads independently (`100`/page on GitHub, `/diffstat` on Bitbucket); patches are fetched **only when a user opens a file**.
- Full PR diffs are never loaded into a `String`: GitHub streams `Accept: application/vnd.github.diff` and stops reading the moment the target file's diff section ends; Bitbucket streams `/diff/{spec}?path=...`.
- Custom bounded line reader caps single-line memory at **20,000 chars** (minified files can't exhaust heap) and marks long lines `truncatedLine = true` with commenting disabled.
- Budgets (`DiffBudgetConfig`): **2 MiB** inline patch per file, **10,000** parsed lines per file (initial render **1,000**, **1,000** per "Load more" chunk via `LazyColumn`), **20 MiB** per PR viewing session download budget (`SessionDiffBudget`) with explicit user "Extend budget" action.
- Explicit states for **binary**, **generated/oversized**, **missing/not found patch**, **provider-truncated mid-hunk** (verified by remaining expected hunk line counts at hunk boundaries/EOF), **local safety truncation**, and **session budget exhausted**, plus "Open in provider" and "Extend session budget" actions.
- Parsed diffs cached on private disk keyed by `SHA-256(workspaceId | repoFull | prNumber | baseSha | headSha | path)` — base or head SHA changes automatically invalidate them. Cache evicts files older than 24h or >50 MiB total, and never stores HTTP headers.

## Security and privacy

- No backend, OAuth flow, password login, or embedded service credentials.
- Tokens encrypted with AES-256/GCM using an Android Keystore key (`KeystoreTokenCipher`) and stored encrypted in private Room storage. Plaintext lives briefly in memory during requests and `CharArray` copies are zeroed in `finally`.
- `SafeAuthInterceptor` attaches credentials **only** to `https://` URLs on allowlisted provider hosts (`api.github.com` for GitHub, `api.bitbucket.org` for Bitbucket). Never sent on cleartext (except loopback in MockWebServer tests with explicit test flag), never across hosts. Bitbucket `next` pagination URLs and async `Location` task URLs are validated against allowlisted hosts before use.
- `Redactor` scrubs registered token strings (and their Base64 forms), `Bearer`/`Basic` headers, GitHub (`ghp_`, `gho_`, `ghs_`, `github_pat_`) and Atlassian (`ATATT`) patterns, sensitive URL query parameters, and URL user-info. Used on all surfaced errors and diagnostics.
- Backup disabled (`android:allowBackup="false"`) and `fullBackupContent` / `dataExtractionRules` exclude all domains; `usesCleartextTraffic="false"` plus `network_security_config`.
- Token input obscured (`PasswordVisualTransformation`, `KeyboardType.Password`), `FLAG_SECURE` on token-entry screens and dialogs, token field cleared immediately on submit, **no token copy after saving** and no reveal/copy in Settings.
- Safe Markdown uses CommonMark AST -> Compose `Text` (no WebView, raw HTML tags ignored, images never auto-fetched, `javascript:`/`data:`/`intent:` schemes blocked, external links always confirmed in a dialog before `ACTION_VIEW`).
- Diagnostics in Settings has **Copy sanitized details** with tokens, credentials, and email identifiers omitted.
- No analytics or crash-reporting SDKs.

## Release pipeline and self-update

### GitHub Actions

- **`.github/workflows/ci.yml`** — triggers on PRs and pushes to non-main branches. Top-level `permissions: contents: read`, no release secrets. Validates Gradle wrapper (`gradle/actions/wrapper-validation`), runs a **SHA-256-verified gitleaks 8.30.1** binary secret scan, runs `testDebugUnitTest lintDebug assembleDebug`, uploads reports and a debug APK artifact (never a release). Third-party Actions are pinned to full commit SHAs (`actions/checkout` v7.0.1, `actions/setup-java` v6.3.0, `actions/upload-artifact` v7.0.2, `gradle/actions` v6.5.0).
- **`.github/workflows/release.yml`** — triggers on every push to `main`:
  - Intentionally **no** `concurrency` group or `cancel-in-progress`, so every push runs independently to completion.
  - Job `contents: write` permission for creating releases via automatic `GITHUB_TOKEN` (`GH_TOKEN`).
  - Fails clearly **before building** if any of the four signing secrets (`ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD`) is missing — never generates random keys or publishes unsigned APKs.
  - Runs gitleaks scan, unit tests, and lint **before** release build.
  - Monotonic `versionCode = GITHUB_RUN_NUMBER + VERSION_CODE_OFFSET` (`VERSION_CODE_OFFSET` variable default `0`); `versionName = ${RELEASE_BASE_VERSION}-dev.${versionCode}` (default base `0.1.0`); tag `v${versionName}`. Tag suffix always matches `versionCode` (metadata agreement preserved for any offset).
  - Decodes keystore to `$RUNNER_TEMP` with an `EXIT` trap deleting it after the job; passes keystore path/passwords only via environment.
  - Verifies APK signature with `apksigner verify --print-certs` and `versionCode`/`versionName` with `aapt dump badging`.
  - Generates `app-release.apk` (stable name), `release-metadata.json` (`schemaVersion: 1`, `versionCode`, `versionName`, `commitSha`, `apkAssetName`, lowercase `apkSha256`, `minSdk: 26`), and `checksums.txt`, cross-checked by script before upload.
  - Refuses to overwrite an existing tag release; creates non-draft, non-prerelease release for `${{ github.sha }}` with `--latest=false`.

### In-app updates (`core/update`)

- Public repo coordinates `BuildConfig.UPDATE_REPOSITORY_OWNER` / `UPDATE_REPOSITORY_NAME` default to `artsiom6666` / `git_app` (overridable at build time; non-secret).
- On launch checks at most once every **6 hours** (`PreferenceStore.lastUpdateCheckAt`), plus manual **Check for update** in Settings. Uses an OkHttp client with **no auth interceptors or headers**.
- Queries `/releases?per_page=30`, never relies on mutable `latest` flag. Ranks non-draft, non-prerelease releases with `app-release.apk` and `release-metadata.json` assets by **versionCode parsed from tag** descending, then confirms metadata asset (size cap 64 KiB): `schemaVersion == 1`, tag/metadata `versionCode` agreement, `apkAssetName == "app-release.apk"`, hex SHA-256, `minSdk <= deviceSdk`, hex `commitSha`, and `remote.versionCode > installed.versionCode` (never compares version names, never downgrades, same `versionCode` different commit never prompts).
- Prompt shows installed/new versions, commit SHA, release notes, and **Download and install**, **Open release**, **Later**.
- Download follows only HTTPS redirects to non-private/non-loopback hosts (manual redirect loop, max 5 hops, cleartext refused), caps size at `min(200 MiB, asset.size)`, hashes SHA-256 on the fly, deletes partial/corrupt files on mismatch, and verifies APK manifest package equals installed package and manifest `versionCode` equals metadata before handoff.
- Installer flow: `REQUEST_INSTALL_PACKAGES` declared; guides user via `ACTION_MANAGE_UNKNOWN_APP_SOURCES` and resumes automatically on `ON_RESUME` once granted. Commits `PackageInstaller.Session` with an internal **Activity `PendingIntent`** (`PackageInstallerResultActivity`, non-exported, translucent, `excludeFromRecents`) so system delivers results to a foreground Activity and `STATUS_PENDING_USER_ACTION` can launch `CONFIRM_INSTALL` without Background Activity Launch blocks. Terminal statuses (`STATUS_SUCCESS`, `STATUS_FAILURE_ABORTED` cancellation, `STATUS_FAILURE_INCOMPATIBLE` signature mismatch, `STATUS_FAILURE_STORAGE`, `STATUS_FAILURE_INVALID`, `STATUS_FAILURE_BLOCKED`, `STATUS_FAILURE_TIMEOUT`, `STATUS_FAILURE_CONFLICT`) are shown to the user and persisted across process death during APK replacement. Silent installation is never promised.

## Build, test, and verification commands

Requires **JDK 21** (Gradle 8.13 + AGP 8.11.2 support JDK 17–21; verified with Zulu 21) and Android SDK **platforms;android-36**, **build-tools;35.0.0**, and **platform-tools**. Set `JAVA_HOME` to a real JDK home (on macOS, `/usr/bin/java` is a stub — use `/usr/libexec/java_home -v 21`).

```bash
export JAVA_HOME="$(/usr/libexec/java_home -v 21)"
export ANDROID_HOME="$HOME/Library/Android/sdk"   # or your SDK path
export ANDROID_SDK_ROOT="$ANDROID_HOME"

./gradlew testDebugUnitTest lintDebug assembleDebug
# On a connected authorized device or booted emulator:
./gradlew connectedDebugAndroidTest
```

Manual real `PackageInstaller` upgrade test (opt-in only, skipped during normal `connectedDebugAndroidTest`):

1. Build and install `versionCode=1` debug APK and matching `app-debug-androidTest.apk`.
2. Build a `versionCode=2` debug APK signed with the **same** debug key (`./gradlew assembleDebug -PPR_VERSION_CODE=2 -PPR_VERSION_NAME=0.1.0-dev.2`).
3. Push the v2 APK to `/storage/emulated/0/Android/data/com.prworkspace.app.debug/files/incoming_v2.apk` and grant install-source appop (`adb shell appops set com.prworkspace.app.debug REQUEST_INSTALL_PACKAGES allow`).
4. Run with `-e runManualUpgrade true` (and tap Android's system **Update** confirmation button when it appears):
   `adb shell am instrument -w -r -e runManualUpgrade true -e class com.prworkspace.app.ApkSelfUpgradeInstrumentedTest#commitVersionCode2Session com.prworkspace.app.debug.test/androidx.test.runner.AndroidJUnitRunner`

## Verification performed (actual results)

Verified on Apple Silicon macOS (arm64), Zulu JDK 21.0.12, and dedicated headless emulator **PrWorkspaceTest35** (Android 15 / API 35, `google_apis/arm64-v8a`) via ADB:

- **Build:** `assembleDebug` succeeded. Skill `native-build.sh` produced `BUILD_OK` APK package `com.prworkspace.app.debug`, SHA-256 `563771302206a0f7b2df848d64aed691e724be5b61a5cf19f5e2c3f88d67cdc8` (matches `app/build/outputs/apk/debug/app-debug.apk` bit-for-bit). `apk-verify.sh` installed and launched that exact APK (`payloadSha256` verified) and captured its launch screen and UI tree.
- **JVM unit & MockWebServer contract tests:** **39 run, 39 passed, 0 failures** — queue priority/dedup/sort/isolation, superseded requested changes, header construction & host-allowlist negative tests (tokens never sent to non-allowlisted hosts or cleartext), Basic/Bearer construction, redaction, `OperationState` mappings, diff parser line/position/inline mapping, binary files, 500k-char lines, line/byte caps, incomplete provider hunks, session budget, update metadata/tag agreement/monotonic version/SHA-256/HTTPS SSRF rules, PackageInstaller status descriptions, Markdown link/HTML safety, and MockWebServer contract tests for GitHub GraphQL/REST/inline comments/3,000-file cap/merge stale-head/publish-draft and Bitbucket Basic validation/authored/assigned 400 fallback/mergeability checks/per-path diff/async merge 202 + task polling + untrusted task URL refusal.
- **Lint:** `lintDebug` **passed (0 errors)**, no lint baseline used.
- **Connected instrumented tests:** **9 total — 8 passed, 0 failed, 1 skipped** (the opt-in manual upgrade test skipped by `Assume`):
  - Real Android Keystore AES/GCM round-trip and tamper rejection.
  - Two workspaces with separate UUIDs and encrypted credentials isolated in Room; `replaceToken` keeps one workspace row and updates only its credential; workspace deletion cascades `workspace_credentials` and PR cache rows while leaving the other workspace intact.
  - Compose UI tests on device: exact 3-section priority order even when `updatedAt` chronology disagrees, attention marker visible, first-launch CTA click and token links, Bitbucket onboarding fields reachable via `performScrollTo`.
  - Visual screenshot capture tests of production screens with synthetic cached data (light/dark Home, Workspace screen, rich diff viewer with inline thread, Merge dialog, Conversation with Markdown, Create PR screen) — inspected and revised for real layout defects found.
- **Interactive checks on installed APK via ADB:**
  - First-launch screen rendered and **Add workspace** opens onboarding.
  - Window `fl` flags include `SECURE` (`FLAG_SECURE`) on token screen; screenshots of token screen come out black; token `EditText` has `password="true"`; tapping token field shows software keyboard (`mInputShown=true`).
  - Settings **Check for update** performed a real anonymous HTTPS call to `https://api.github.com/repos/artsiom6666/git_app/releases` from the emulator and reported `You're on the newest release (0.1.0-debug (1)).` (repository currently has no published releases).
  - **Copy sanitized details** copied and showed confirmation.
- **Real same-signature upgrade via `PackageInstaller.Session`:** installed versionCode `1` APK upgraded in place to versionCode `2` debug APK signed with the **same certificate SHA-256** (`399b2be2…`). Android's real `com.google.android.packageinstaller` confirmation dialog appeared and **Update** was tapped; app was replaced without uninstall and internal `filesDir` sentinel survived (`data_preserved: true`).
  - Found and fixed during this test: original `BroadcastReceiver` `context.startActivity` (and plain `PendingIntent.send()`) for `STATUS_PENDING_USER_ACTION` was blocked by Android 15 BAL (`Background activity launch blocked` / `BAL_BLOCK`). Later production release testing (`dev.7` -> `dev.8`) showed that a system-sent **Activity** `PendingIntent` trampoline (`PackageInstallerResultActivity`) is also BAL-blocked on Android 15 (`balRequireOptInByPendingIntentCreator=true`, leaving ghost `ActivityRecord`s without `onCreate`), and that this handoff code runs in the **installed** version. Replaced with a non-exported `BroadcastReceiver` callback (`PackageInstallerResultReceiver` via `PendingIntent.getBroadcast` with `FLAG_MUTABLE`) plus a foreground UI **Confirm in Android** button, and moved session APK streaming/fsync to `Dispatchers.IO` with immediate status feedback.
  - **Upgrading from `v0.1.0-dev.7` or older:** those builds still contain the old Activity `PendingIntent` handoff, so their in-app install button cannot deliver `PackageInstaller` status callbacks on Android 14/15. Install `v0.1.0-dev.8` or newer **manually once** (browser download of `app-release.apk` or `adb install -r`) — signature matches, so it upgrades in place without data loss. From `dev.8` onward, in-app updates use Broadcast callbacks.
- **Security scans & repo settings:** `gitleaks` v8.30.1 (SHA-256-verified binary) reported `no leaks found`. GitHub **secret scanning** and **push protection** enabled on `artsiom6666/git_app` (confirmed via API `status: enabled`).

## Checks not yet performed (owner input needed)

- **Live provider flows with real accounts:** adding real GitHub/Bitbucket tokens, real cross-repo queue sync, real draft create → conflict check → publish/cancel, real comments/inline comments/reviews/merges/branch update, and real `202` merges against live GitHub/Bitbucket Cloud repositories were **not** run because no user tokens were provided (and tests must not use unprovided credentials). These are implemented and covered by MockWebServer contract tests and unit tests; run against owner-controlled disposable repos with locally supplied tokens before release.
- **Production signed release workflow on GitHub Actions:** verified across signed non-draft, non-prerelease releases starting from `v0.1.0-dev.2` (run `52004464625`). Downloaded APK SHA-256 matches `release-metadata.json` and `checksums.txt`, signer certificate SHA-256 is `285d7a3a2a5a954ecc0321245a77ebc9ee5dbd8cbc23d68af7d929e3a9e3db87`. Earlier in-app self-update `v2` -> `v5` succeeded on emulator; updates from `<= v0.1.0-dev.7` require one manual install of `>= v0.1.0-dev.8` because of the installed-side BAL bug described above.
- **Real GitHub Actions CI runs** are triggered on the feature branch and pull request; verify the run status on the PR before merging.
- **Signing key and branding decision:** current `applicationId` is `com.prworkspace.app` and label `PR Workspace`; confirm final branding before first public release. Do not merge to `main` without configuring signing secrets first if you expect releases on every merge.

## Owner checklist before first public release

1. Decide final app name and `applicationId` (update `strings.xml` / `app/build.gradle.kts` and namespace as desired).
2. Confirm public update repository (`UPDATE_REPOSITORY_OWNER` / `UPDATE_REPOSITORY_NAME` defaults already point to `artsiom6666/git_app`).
3. Generate and securely back up a persistent release keystore outside Git (never commit `.jks`/`.keystore`).
4. Add Actions secrets `ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD` (optional variables `UPDATE_REPOSITORY_OWNER`, `UPDATE_REPOSITORY_NAME`, `VERSION_CODE_OFFSET`, `RELEASE_BASE_VERSION` documented in [`docs/OWNER_CONFIGURATION.md`](docs/OWNER_CONFIGURATION.md)).
5. Merge PR to `main` -> `release.yml` builds, tests, signs, verifies, and publishes `app-release.apk` + `release-metadata.json` + `checksums.txt` -> open app on device to verify real update prompt, download, verification, and upgrade.
