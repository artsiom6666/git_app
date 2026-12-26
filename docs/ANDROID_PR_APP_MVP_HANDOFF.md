# Android PR Workspace — MVP implementation handoff

## 1. Purpose and execution instructions

Build a native Android application centered on pull requests for **GitHub Cloud** and **Bitbucket Cloud**. A user adds a token as a new local workspace. The app aggregates review work across those workspaces without requiring a backend.

This document is the product and technical contract for the implementing agent. Planning is complete; do not restart product research unless an API response disproves an assumption. Implement in the phases in section 15, keep each phase testable, and report actual build/device verification rather than assumed results.

Before the first public release, obtain these owner-specific values if they are not already present in the project:

- Final app name and unique `applicationId`.
- Public GitHub repository owner/name used for releases and update checks.
- A persistent Android release keystore, backed up securely outside Git, and its GitHub Actions secrets.

Do not block initial source scaffolding on branding or signing configuration. Never commit real tokens, keystores, passwords, `local.properties`, user fixtures, or private repository data. Do not push to `main` or publish a release unless the owner has asked for that workflow and supplied the required signing setup.

## 2. MVP scope

### Required

1. Native Android app with token-defined workspaces for GitHub and Bitbucket Cloud.
2. Startup screen showing all workspaces and a cross-workspace PR queue.
3. Workspace screen with the same PR prioritization, scoped to that workspace.
4. Priority order:
   - **Needs attention:** open PRs authored by the current user with current, unresolved requested changes.
   - **Assigned to me:** open PRs where the user is a requested reviewer or assignee.
   - **My open PRs:** remaining open PRs authored by the user.
5. Create PR flow with repository/source/target selection, title, description, reviewers, change preview, and conflict preview before publishing.
6. PR details with description, metadata, review state, changed files, general comments, and inline diff comments.
7. Review actions: comment, approve, and request changes.
8. Merge actions: merge commit and squash merge, subject to repository permissions and allowed strategies.
9. Update source branch when the target has moved ahead:
   - GitHub: native in-app update-branch action.
   - Bitbucket: open the provider's native branch “Sync now” flow; do not fake an API implementation.
10. Large-diff handling with lazy file loading, bounded memory, streaming, truncation states, and no automatic loading of huge raw files.
11. Local encrypted token storage and private PR caching.
12. Public-repository APK releases on every successful push to `main` through GitHub Actions.
13. In-app update checks against the public repository, update prompt, verified APK download, and Android installer handoff.

### Explicit non-goals for MVP

- No application backend, OAuth login, password login, or embedded service credentials.
- No real-time push-notification infrastructure. Manual refresh, foreground refresh, cached data, and optional periodic WorkManager refresh only.
- No local source editor, conflict resolver, full repository clone, or general Git client.
- No issues, actions/logs viewer, repository administration, or broad repository browser.
- No Bitbucket Data Center, GitHub Enterprise Server, GitLab, or other providers.
- No silent APK installation or Play Store in-app-update dependency.
- No promise that all providers expose identical functionality. Use capability flags and explain unsupported actions in the UI.

## 3. Confirmed provider capabilities and required fallbacks

| Capability | GitHub Cloud | Bitbucket Cloud | MVP behavior |
|---|---|---|---|
| Token authentication | Fine-grained PAT recommended; Bearer header | Personal API token uses Atlassian email + token via Basic; workspace access tokens use Bearer | Provider-specific setup, one common domain interface |
| List authored/review-requested PRs | Search and PR APIs | Workspace authored-PR endpoint plus repository PR queries | Normalize and deduplicate locally |
| Create PR and assign reviewers | Supported | Supported, reviewers by UUID | Common create flow |
| General and inline comments | Supported through issue/review-comment APIs | Supported through PR comments with inline metadata | Common comment composer |
| Approve/request changes | Review API | Approve and request-changes endpoints | Common review actions |
| Merge/squash | `merge` and `squash` methods | `merge_commit` and `squash` strategies | Show only repository-allowed strategies |
| Existing-PR conflict state | `mergeable` is `true`, `false`, or `null`; poll while `null` | Mergeability-checks endpoint includes Git conflicts and blockers | Common `checking/ready/conflicted/unknown` model |
| Update branch after target advances | Update-branch endpoint | Web UI has “Sync now”; no documented public PR equivalent was found | Native on GitHub, external Bitbucket sync fallback |
| Async mutation handling | Refresh and handle head-SHA conflict | Merge can return `202` plus task-status polling | Repository operation state machine |
| Large PR file list | Paginated; maximum 3,000 files returned | Diffstat and diff endpoints | Paginate, detect provider limits, never claim completeness when truncated |

The core GitHub PR behavior is documented in the official PR and review APIs. [GitHub PR API](kimi-cite://web?url=https%3A%2F%2Fdocs.github.com%2Fen%2Frest%2Fpulls%2Fpulls "citation"), [GitHub review API](kimi-cite://web?url=https%3A%2F%2Fdocs.github.com%2Frest%2Fpulls%2Freviews "citation")

Bitbucket creation, reviewers, comments, approval, merge strategies, diff, mergeability, and asynchronous merge status are covered by its PR API. [Bitbucket PR API](kimi-cite://web?url=https%3A%2F%2Fdeveloper.atlassian.com%2Fcloud%2Fbitbucket%2Frest%2Fapi-group-pullrequests%2F "citation")

Bitbucket documents “Sync now” as the web flow for a source branch behind its destination. [Bitbucket merge documentation](kimi-cite://web?url=https%3A%2F%2Fsupport.atlassian.com%2Fbitbucket-cloud%2Fdocs%2Fmerge-a-pull-request-in-bitbucket-cloud%2F "citation")

## 4. Workspace and authentication contract

### Domain meaning of “workspace”

A workspace is a **local security and aggregation boundary created from one added token**, not necessarily a provider organization. Assign it a random local UUID. Never use the token, a token hash, or a token prefix as the database primary key.

```text
Workspace
- id: local UUID
- provider: GITHUB | BITBUCKET
- displayName: user-editable
- providerOwnerOrWorkspace: GitHub owner if known; Bitbucket workspace slug required
- accountId: stable provider identity used for author/reviewer comparisons
- accountDisplayName and avatarUrl
- authKind: provider-specific enum
- bitbucketEmail: only when required for personal API-token Basic auth
- enabled, createdAt, lastSuccessfulSyncAt, lastError
```

The token is stored separately under the local workspace UUID. Multiple tokens may refer to the same provider account or provider workspace; they remain separate app workspaces as requested.

### GitHub onboarding

1. User selects GitHub and pastes a PAT. Fine-grained PAT is the recommended/default type; classic PAT may be accepted for compatibility.
2. Token input is obscured, excluded from autofill, logs, analytics, screenshots where practical, and crash reports.
3. Validate with `GET /user`, then perform a minimal repository/PR permission probe.
4. Derive the current account identity. Allow an editable workspace label and optional owner/resource-owner label.
5. Query within the token's visible resources; do not assume one classic PAT is limited to one organization.
6. Explain organization approval, SSO authorization, expiration, and repository selection errors without exposing the token.

Recommended permissions for the full MVP:

- Metadata: read.
- Pull requests: read/write.
- Contents: read/write for merge and branch update.
- Issues: read/write for general PR conversation comments.

Fine-grained PATs can authenticate to GraphQL as well as REST. [GitHub GraphQL authentication](kimi-cite://web?url=https%3A%2F%2Fdocs.github.com%2Fen%2Fgraphql%2Fguides%2Fforming-calls-with-graphql "citation")

**Compatibility note:** current GitHub documentation lists Checks API access as a fine-grained PAT limitation. For MVP, use PR merge state and commit statuses where available; do not require full check-run details for the core flow. [GitHub PAT limitations](kimi-cite://web?url=https%3A%2F%2Fdocs.github.com%2Fen%2Fauthentication%2Fkeeping-your-account-and-data-secure%2Fmanaging-your-personal-access-tokens "citation")

### Bitbucket onboarding

Support personal API tokens first because they represent the human reviewer:

1. User selects Bitbucket Cloud.
2. User enters the Bitbucket workspace slug, Atlassian email, and API token.
3. Authenticate with HTTP Basic (`email` as username, token as password), validate `GET /2.0/user`, and verify workspace/repository access.
4. Store the stable account UUID for reviewer/author matching. Email is an authentication identifier required by Bitbucket, not a password login.

Recommended personal API-token scopes, requested explicitly because these scopes do not implicitly include one another:

- `read:user:bitbucket`
- `read:workspace:bitbucket`
- `read:repository:bitbucket`
- `read:pullrequest:bitbucket`
- `write:pullrequest:bitbucket`

Optionally support Bitbucket workspace access tokens as a second authentication kind: Bearer token plus workspace slug. Clearly label that actions appear as the access-token identity. If the user wants a human's review queue with such a token, require selection of the human account UUID and explain that merge/comment attribution still belongs to the token. This secondary mode must not delay the personal-token MVP.

Do not add deprecated app passwords to new onboarding. Bitbucket documents the personal-token Basic requirement and access-token Bearer model in its REST authentication guide. [Bitbucket authentication and scopes](kimi-cite://web?url=https%3A%2F%2Fdeveloper.atlassian.com%2Fcloud%2Fbitbucket%2Frest%2F "citation")

### Workspace management

- Add, rename, refresh, disable/enable, and remove workspace.
- Removing a workspace requires confirmation and deletes its encrypted credential, cached PR data, drafts, and downloaded temporary diffs.
- An expired/revoked token marks only that workspace unhealthy; other workspaces continue to load.
- Token replacement creates updated credentials for the same local workspace only through an explicit “Replace token” action. “Add token” always creates a new workspace.

## 5. UX and information architecture

Use native Android conventions with Kotlin, Jetpack Compose, and Material 3. Favor a quiet developer-tool interface: readable typography, compact metadata, clear section headers, and provider-neutral styling. Use an attention icon plus text, not color alone. Support dark/light themes, dynamic type, long titles, landscape/tablet layouts, and accessible touch targets.

### A. First launch

- Empty state explaining that each token becomes a workspace.
- Primary action: **Add workspace**.
- Secondary links to provider token-creation instructions.
- No request for username/password except Bitbucket's required email identifier.

### B. Home after launch

Render cached data immediately, then refresh.

1. Top bar: app name, global refresh, settings/update indicator.
2. Workspace strip/list: icon, editable name, provider, health/sync state, assigned/attention counts.
3. Aggregated sections in this exact order:
   - **Needs attention**
   - **Assigned to me**
   - **My open PRs**
4. Each PR row: attention icon where applicable, title, repository, PR number, source → target, workspace, author, updated time, review/check/conflict summaries when available.
5. Pull-to-refresh, pagination/incremental loading, and per-workspace nonblocking errors.
6. Empty, offline-stale, loading, partial-failure, token-expired, and no-permission states.

### C. Workspace screen

- Same section ordering and row contract as Home, scoped to one token/workspace.
- Header with sync health and workspace actions.
- Primary **Create PR** action.
- Default tabs/filters are the three required sections; optional repository and status filters must not change default ordering.

### D. PR details

- Header: title, number, repository, state, author, source → target, draft/conflict/behind indicators.
- Tabs: **Conversation**, **Files**, **Commits**; checks summary may be in the header or Conversation.
- Sticky bottom action area or overflow menu appropriate to screen width:
  - Comment
  - Approve
  - Request changes
  - Merge
  - Squash and merge
  - Update branch / Sync now
- Destructive or irreversible actions require confirmation, display repository and PR identity, and disable duplicate submission while running.
- Merge dialog shows current head SHA, allowed strategies, optional commit message, close-source-branch choice where supported, and permission/rule failures.

### E. Create PR and conflict preview

The reliable cross-provider way to preview provider-computed conflicts before a PR is open for review is an **explicit draft preview**:

1. Select repository, existing source branch, target branch, title, description, and reviewers.
2. Load compare summary, ahead/behind information where available, commits, and the changed-file preview before any PR is created.
3. User taps **Create draft & check conflicts**. Copy must explain that this creates a visible draft PR.
4. Create a draft through the provider, then poll mergeability with bounded backoff.
5. Show ready, conflicts, blockers, or unknown state. Never show “no conflicts” while status is pending/unknown.
6. User taps **Open pull request** to publish/ready the draft. If conflicts exist, allow publishing only after an explicit acknowledgment; conflicts do not inherently make a PR invalid.
7. GitHub: use `markPullRequestReadyForReview` through GraphQL. Bitbucket: update the PR's draft state.
8. Cancelling a created draft requires confirmation and closes/declines it; providers do not offer a true “delete PR and erase history” operation.

Do not silently create a draft when the user only taps “Preview.” A strict guarantee of conflicts before creating any provider PR object would require a local Git merge simulation and is outside MVP.

## 6. PR priority and identity rules

Normalize provider-specific identities to stable IDs, never display names.

1. **Needs attention** means the PR is open, authored by `workspace.accountId`, and at least one reviewer currently has requested changes that has not been superseded by a later approval, dismissal, or provider-specific resolution.
2. Do not surface a stale historical `CHANGES_REQUESTED` review after the same reviewer later approved.
3. **Assigned to me** means open and either:
   - GitHub: `review-requested:@me` or `assignee:@me`.
   - Bitbucket: current account UUID appears in reviewers, with assignee support if exposed.
4. **My open PRs** means open and authored by the current account.
5. Deduplicate by `(workspaceId, repositoryId, prId)` using the first matching section: attention → assigned → authored.
6. Sort inside each section by most recently provider-updated first; keep section headers even when empty where helpful.
7. Refresh requested-change state in bounded concurrency and cache it. Do not block all authored PRs on slow review-detail calls.

For GitHub, use Search/GraphQL to reduce cross-repository list calls. For Bitbucket, use the workspace authored-PR endpoint for authored PRs and paginated repository PR queries with reviewer filters for assigned PRs. Limit concurrency, use partial `fields` responses, and make repository discovery incremental so a large workspace does not freeze the whole screen.

## 7. Recommended technical architecture

### Stack

- Native Kotlin, single Android application module initially.
- Jetpack Compose + Material 3 + Navigation Compose.
- MVVM with unidirectional state flow; lifecycle-aware `StateFlow` UI state.
- Hilt for dependency injection.
- Retrofit/OkHttp + Kotlin serialization for provider APIs; GitHub GraphQL only where it materially reduces calls.
- Room for workspaces metadata, normalized PR summaries/details, comments, review state, and sync metadata.
- Android Keystore-backed AES/GCM encryption for token material; encrypted values in private app storage.
- DataStore for nonsecret preferences.
- Paging 3 for large collections; WorkManager for optional bounded background refresh and update checks.
- Coil for avatars; a safe Markdown renderer with external-link confirmation and no arbitrary HTML/JavaScript execution.

Use the current stable Android Gradle Plugin, Kotlin, compile/target SDK available in the implementation environment and record the selected versions. Use `minSdk 26` unless the existing project requires otherwise.

### Package boundaries

```text
core/model          normalized domain models and capability flags
core/common         paging, errors, clock, redaction, operation state
core/security       token encryption, secure storage, log redaction
core/update         release metadata, version comparison, APK verification/install
data/local          Room, DataStore, cache invalidation
data/remote         provider-neutral HTTP configuration and error mapping
data/github         GitHub DTOs, REST/GraphQL adapters, auth interceptor
data/bitbucket      Bitbucket DTOs, REST adapters, auth interceptor
data/repository     sync orchestration, offline cache, provider aggregation
domain/workspace    add/validate/remove/replace token use cases
domain/pr           queues, details, create, comment, review, merge, sync
feature/home        aggregated home and workspace lists
feature/prdetail    conversation, files, review and merge actions
feature/createpr    compare, draft preview, publish
feature/settings    workspaces, app update, diagnostics without secrets
```

### Provider interface

Define a provider-neutral `GitHostingProvider` rather than leaking DTOs into UI:

```text
validateWorkspace()
currentAccount()
listRepositories()
listAssignedPullRequests()
listAuthoredPullRequests()
getPullRequest()
getReviewsAndActivity()
getComments() / addGeneralComment() / addInlineComment()
getChangedFilesPage() / getFileDiff()
compareBranches()
createDraftPullRequest() / publishPullRequest()
approve() / requestChanges()
merge(method, expectedHeadSha, message)
updateBranchCapabilities() / updateBranch()
```

Expose `ProviderCapabilities` per repository/workspace, including `canMerge`, `canSquash`, `canUpdateBranchInApp`, `canRequestChanges`, `supportsInlineComments`, and `supportsFullChecks`. UI availability must derive from these capabilities and current PR state.

### Network and sync

- Use a separate authenticated client per workspace; never share an interceptor token across workspaces.
- Send GitHub credentials only to GitHub API hosts and Bitbucket credentials only to Bitbucket API hosts.
- Update checks use a separate unauthenticated client.
- HTTPS only; no cleartext traffic.
- Bounded concurrency across workspaces and repositories; cancellation when screens close.
- Honor pagination, `Retry-After`, provider rate-limit headers, and exponential backoff with jitter.
- Use GitHub conditional requests where useful and Bitbucket partial responses to reduce payloads.
- Cache successful data with timestamps; show stale/offline state instead of clearing the UI on errors.
- Invalidate PR diff caches when base or head SHA changes.

## 8. Local data and operation model

Use normalized entities for `Workspace`, `Repository`, `PullRequest`, `ReviewState`, `Comment`, `ChangedFile`, and `SyncState`. Keep provider raw IDs and JSON only where needed for debugging; sanitize persisted payloads.

Use a common operation state machine for create/comment/review/merge/update:

```text
IDLE -> CONFIRMING -> RUNNING -> SUCCESS
                           -> RETRYABLE_ERROR
                           -> PERMISSION_ERROR
                           -> STALE_HEAD
                           -> CONFLICTED
                           -> UNKNOWN_REFRESH_REQUIRED
```

Rules:

- Disable duplicate submissions while running.
- Include expected head SHA for GitHub merge; on mismatch refresh instead of retrying blindly.
- Poll Bitbucket async merge task status and tolerate app recreation by persisting the task reference.
- After any successful mutation, refresh the affected PR and relevant queues.
- Do not optimistically show a merge as successful before provider confirmation.
- Save unsent general comment/create-PR drafts locally per workspace and PR; do not cache tokens in draft records.

## 9. Large-diff and large-file design

This is a required MVP feature, not a later optimization.

1. Load changed-file metadata first; render file navigation independently of patches.
2. Paginate GitHub file lists (100 per page where possible). Use Bitbucket diffstat first and per-path diff retrieval where supported.
3. Fetch a patch only when the user opens that file. Do not download the full PR raw diff into a single String.
4. Stream network responses to a private temporary file and parse hunks on a background dispatcher. Bound the bytes read before parsing.
5. Render hunks with lazy composables and incremental “load more” chunks; do not compose thousands of lines at once.
6. Initial budgets, adjustable in one configuration object:
   - 2 MiB inline patch per file.
   - 10,000 parsed diff lines per file, initially render 1,000 and page the rest.
   - 20,000 characters displayed per single line before truncation.
   - 20 MiB total downloaded patch data per PR viewing session unless the user explicitly loads more.
7. Show explicit states for binary files, generated/minified files, missing provider patch, oversized file, truncated provider response, and local safety truncation. Include “Open in provider” fallback.
8. Never label a truncated file list or diff as complete. GitHub's file-list endpoint is capped at 3,000 files; display that limit when reached.
9. Provide unified view for MVP, line numbers, addition/deletion/context styling, optional line wrap, and file-level comment anchors. Side-by-side diff is post-MVP.
10. Inline comments must use provider line/position mapping, not visible list indices. Disable commenting on truncated/outdated hunks and explain why.
11. Keep memory bounded under large minified files and very long lines. Add performance tests with multi-megabyte patches and thousands of files.
12. Cache parsed metadata by repository + PR + baseSHA + headSHA + path; evict old temporary files and never include authorization headers in cached content.

GitHub's documented per-PR file-list cap is 3,000 files. [GitHub PR file list](kimi-cite://web?url=https%3A%2F%2Fdocs.github.com%2Fen%2Frest%2Fpulls%2Fpulls%3FapiVersion%3D2026-03-10 "citation")

## 10. Public GitHub project and CI/CD

Use two workflows.

### `.github/workflows/ci.yml`

Trigger on pull requests and pushes to non-main branches as useful:

- Validate Gradle wrapper.
- Run unit tests, lint, and `assembleDebug`.
- Run Compose/UI tests on an emulator when stable enough for CI.
- Do not expose release secrets to forked pull requests.
- Do not publish release APKs from PR builds.

### `.github/workflows/release.yml`

Trigger on every `push` to `main`:

1. Let every push run independently. Do not use an Actions concurrency group that cancels an older pending run when a newer push arrives, because that would violate the every-push release requirement. Unique run numbers and tags prevent asset/release collisions.
2. Run tests and lint; release only when they pass.
3. Set a monotonically increasing `versionCode` from `GITHUB_RUN_NUMBER` plus a documented offset if needed. Do not reset the offset on rerun.
4. Set `versionName` from a base version plus run number, for example `0.1.0-dev.42`; tag `v0.1.0-dev.42`.
5. Decode the release keystore into a temporary runner path, build/sign the release APK, and delete temporary key material after the job.
6. Generate SHA-256 for the APK and a small `release-metadata.json` asset.
7. Create a unique non-draft, non-prerelease GitHub Release for that commit, with stable asset names such as `app-release.apk`, `release-metadata.json`, and `checksums.txt`.
8. Do not rely on the mutable “latest release” flag: an older build can finish after a newer one. The app must select the highest valid `versionCode` across published releases instead. Use the workflow's automatic `GITHUB_TOKEN` with explicit `contents: write`; it is not a committed credential.
9. Pin third-party Actions to full commit SHAs and minimize workflow permissions.

Example metadata contract:

```json
{
  "schemaVersion": 1,
  "versionCode": 42,
  "versionName": "0.1.0-dev.42",
  "commitSha": "full-commit-sha",
  "apkAssetName": "app-release.apk",
  "apkSha256": "lowercase-sha256",
  "minSdk": 26
}
```

### Signing secrets

Store these only in GitHub Actions secrets or an Actions environment, never in tracked files:

- `ANDROID_KEYSTORE_BASE64`
- `ANDROID_KEYSTORE_PASSWORD`
- `ANDROID_KEY_ALIAS`
- `ANDROID_KEY_PASSWORD`

The same signing key must be retained for every release or Android will reject upgrades. Keep an offline owner-controlled backup. If signing secrets are absent, fail the release job clearly; never publish an unsigned or newly/randomly signed APK as an update.

Add ignore rules for `*.jks`, `*.keystore`, `local.properties`, decoded keys, tokens, and private test fixtures. Enable GitHub secret scanning/push protection where available and add a CI secret scan with pinned tooling. GitHub recommends pinning third-party actions and supports scoped secrets in Actions. [GitHub Actions security](kimi-cite://web?url=https%3A%2F%2Fdocs.github.com%2Factions%2Fsecurity-guides%2Fusing-secrets-in-github-actions "citation")

## 11. In-app APK updates

1. Store only public `UPDATE_REPOSITORY_OWNER` and `UPDATE_REPOSITORY_NAME` in build configuration; these are not secrets.
2. On app launch, check at most once every 6 hours, plus a manual **Check for update** action in Settings. Use unauthenticated GitHub release-list endpoints and cache responses. Select the highest valid `versionCode` among non-draft, non-prerelease releases rather than relying on “latest”; use the run number encoded in the tag to identify the candidate, then confirm it against that release's metadata asset.
3. Validate metadata schema, package expectations, asset names, HTTPS URLs, numeric `versionCode`, and agreement between the selected tag and metadata.
4. Prompt only when `remote.versionCode > installed.versionCode`; never compare version names alone and never downgrade. A same-version different commit does not trigger an update.
5. Dialog shows installed/new versions, commit or release notes, and actions **Download and install**, **Open release**, **Later**.
6. Download `app-release.apk` to private app storage with size/time limits and no provider Authorization header. Follow only safe HTTPS release-download redirects.
7. Verify the downloaded byte count and SHA-256 against metadata before opening the installer. Delete corrupt or stale APKs.
8. Declare `REQUEST_INSTALL_PACKAGES` and guide the user to allow installs from this app if required.
9. Hand off through `PackageInstaller.Session` (or an equivalent explicit package installer flow). Android may require user confirmation; silent update is not promised.
10. Handle `STATUS_PENDING_USER_ACTION`, success, signature mismatch, insufficient storage, cancellation, and invalid APK states. Preserve workspaces through a valid same-signature upgrade.

Android documents that package installation can require user intervention and exposes `STATUS_PENDING_USER_ACTION`. [Android PackageInstaller](kimi-cite://web?url=https%3A%2F%2Fdeveloper.android.com%2Freference%2Fandroid%2Fcontent%2Fpm%2FPackageInstaller "citation"), [Android install permission](kimi-cite://web?url=https%3A%2F%2Fdeveloper.android.com%2Freference%2Fandroid%2FManifest.permission%23REQUEST_INSTALL_PACKAGES "citation")

## 12. Security and privacy requirements

- No backend receives tokens or PR content.
- Encrypt tokens with an Android Keystore-backed key; keep plaintext only in memory for the shortest practical time.
- Set backup/data-extraction rules so credentials and private caches are not copied to cloud/device-transfer backups. Disabling backup for the app is acceptable for MVP.
- Redact `Authorization`, Basic credentials, token query parameters, email + token combinations, and signed download URLs from logs and crash reports.
- Never put tokens in PR URLs, Markdown, filenames, analytics, or error messages.
- Use no analytics/crash service in MVP unless explicitly approved; local diagnostics must have a “copy sanitized details” action.
- Protect token-entry screens from screenshots where practical and do not offer token copy after saving.
- Require confirmation before workspace deletion and destructive PR operations.
- Public repository contains source, workflows, docs, sanitized fixtures, and release metadata only—never user tokens or signing material.
- APK SHA-256 checks detect corruption; Android's same-package/same-signature checks remain the upgrade trust boundary.

## 13. Testing plan

### Unit tests

- Workspace UUID separation and provider/auth mapping.
- GitHub Bearer and Bitbucket Basic/Bearer header construction without token leakage.
- Queue classification, superseded requested changes, deduplication, and ordering.
- Provider DTO normalization and pagination.
- Capability-based action visibility.
- Merge strategy mapping, stale-head handling, and Bitbucket async task states.
- Diff parser on context/add/delete lines, renamed/binary files, huge lines, truncation, and inline-comment positions.
- Update metadata validation, monotonic version comparison, and SHA-256 verification.
- Secret redaction for URLs, headers, exceptions, and logs.

### Contract/integration tests

Use sanitized recorded fixtures for both providers. Against owner-controlled disposable repositories and locally supplied tokens, test:

- Token validation and expired/insufficient scopes.
- Authored and review-requested PR discovery.
- Draft create → mergeability → publish/cancel.
- General and inline comments.
- Request changes → author sees Needs attention → later approval clears attention.
- Merge and squash; disallowed strategy and branch-rule errors.
- GitHub update branch; Bitbucket external Sync now link.
- Async merge and stale head.
- Large patch and provider-limit behavior.

Never commit the tokens or real private fixtures used in these tests.

### UI/device verification

Verify representative phone and tablet/landscape layouts, light/dark themes, large font, long titles, empty/loading/offline/error states, and screen-reader labels. Exercise:

1. Add two workspaces and confirm isolation.
2. Home aggregate order and workspace order.
3. Create/preview/publish/cancel flows.
4. Comment, inline comment, approve, request changes, merge, and update actions.
5. Very large file without UI freeze or out-of-memory failure.
6. Update available, no update, corrupt download, installer cancellation, and successful same-signature upgrade.

Follow the Android environment/build/device verification workflow available to the implementing agent. Deliver only an APK actually built from the reported source revision and clearly disclose any unperformed device checks.

## 14. MVP acceptance criteria

MVP is complete only when all are true:

- [ ] A GitHub token and a Bitbucket personal API token each create independent persistent workspaces.
- [ ] Relaunch shows cached workspaces and aggregated PRs before refresh completes.
- [ ] Home and workspace screens use the required attention → assigned → authored ordering with no duplicates.
- [ ] Requested changes on the user's own PR moves it to the top and is visibly marked; later resolution/approval removes that state correctly.
- [ ] User can create a draft PR, inspect changes and conflict status, assign reviewers, and publish or cancel it.
- [ ] User can view PR details/comments/files and add general and valid inline comments.
- [ ] User can comment, approve, request changes, merge, and squash where allowed.
- [ ] GitHub branch update works; Bitbucket presents a clear external Sync now fallback.
- [ ] Very large files are streamed/lazy/truncated safely, with no false complete state or UI-blocking full-diff load.
- [ ] Tokens never appear in source, logs, release assets, or update requests.
- [ ] Every successful push to `main` creates a unique, signed APK release with monotonically increasing version metadata.
- [ ] The app detects a newer release, verifies its APK, and launches the Android installer with user consent.
- [ ] Public repository and CI history contain no committed secrets; PR workflows cannot access release signing secrets.
- [ ] Unit/contract/UI checks pass, and the final APK is built and verified from the delivered source.

## 15. Implementation phases

### Phase 0 — Bootstrap and safety

Create/inspect the Android project, package structure, theme, dependencies, CI skeleton, ignore rules, and documentation for required owner configuration. Establish debug builds and tests before implementing provider logic.

### Phase 1 — Secure workspaces and provider adapters

Implement encrypted storage, workspace CRUD, GitHub and Bitbucket onboarding, validation, stable identities, credential isolation, provider errors, and base domain models. Test two workspaces concurrently.

### Phase 2 — Aggregated queues

Implement repositories, PR normalization, authored/assigned discovery, requested-change state, Room caching, Home and Workspace screens, refresh, pagination, and partial failure. Lock ordering rules with unit tests.

### Phase 3 — PR details and large diffs

Implement Conversation/Files/Commits, comments, safe Markdown, lazy diff viewer, binary/oversize/truncation states, inline comment mapping, and cache invalidation.

### Phase 4 — Create and draft conflict preview

Implement repository/branch/reviewer selection, compare preview, explicit draft creation, mergeability polling, publish/cancel, and local unsent drafts.

### Phase 5 — Review, merge, and branch update

Implement comment/approve/request-changes actions, capability-aware merge/squash confirmations, stale-head recovery, Bitbucket async merge polling, GitHub update branch, and Bitbucket Sync now fallback.

### Phase 6 — Release pipeline and self-update

Configure signed main releases, metadata/assets, version monotonicity, public release checker, verified download, update prompt, and PackageInstaller handoff. Test at least one real upgrade between two differently versioned builds signed by the same key.

### Phase 7 — Hardening and handoff

Run accessibility, large-diff performance, offline/error, secret-leak, public-repository safety, CI, and device checks. Deliver source, verified APK if buildable, setup instructions without secrets, and a list of any provider limitations still visible to users.

## 16. Decisions the implementing agent must preserve

- One added token = one new local workspace.
- Core app is backend-free and direct-to-provider.
- Default PR order is not a generic chronological list.
- Do not silently create PRs during preview; draft creation is a separate explicit step.
- Do not claim Bitbucket in-app branch sync without a supported public API.
- Do not load entire large diffs into memory or treat truncated data as complete.
- Do not commit a signing key merely to make public CI work; Actions secrets are the correct boundary.
- Do not promise silent Android updates.
- Do not sacrifice one workspace's availability because another token failed.
