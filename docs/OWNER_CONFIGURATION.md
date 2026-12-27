# Owner configuration before public release

Scaffolding and CI builds work out of the box with debug signing. Before a public release that other people install and self-update from, confirm or change these owner-specific values.

## 1. App name and `applicationId`

Current defaults (non-placeholder, replaceable):

- App label: `PR Workspace` (`app/src/main/res/values/strings.xml`)
- `applicationId` / `namespace`: `com.prworkspace.app` (`app/build.gradle.kts`)

Changing `applicationId` after users install a release creates a different Android app — decide on the final `applicationId` **before** the first public release.

## 2. Public update repository

The app reads public releases (unauthenticated, HTTPS only) from `UPDATE_REPOSITORY_OWNER` and `UPDATE_REPOSITORY_NAME`.

Defaults in `app/build.gradle.kts` match this repository: `artsiom6666/git_app`.

Override at build time via Gradle properties (values are restricted to `[A-Za-z0-9._-]`):

```bash
./gradlew assembleRelease \
  -PUPDATE_REPOSITORY_OWNER=<owner> \
  -PUPDATE_REPOSITORY_NAME=<repo>
```

`.github/workflows/release.yml` passes these from repository **Variables** (`vars.UPDATE_REPOSITORY_OWNER`, `vars.UPDATE_REPOSITORY_NAME`), falling back to `${{ github.repository_owner }}` and `${{ github.event.repository.name }}`.

## 3. Persistent Android release keystore and GitHub Actions secrets

The release workflow refuses to publish an APK if signing secrets are missing or the APK fails `apksigner` verification. It never generates a random key.

Create a keystore locally (store the passwords in a password manager, never in this repo):

```bash
keytool -genkeypair -v \
  -keystore pr-workspace-release.jks \
  -alias pr-workspace \
  -keyalg RSA -keysize 4096 -validity 10950 \
  -storetype PKCS12
```

Back up `pr-workspace-release.jks` **offline in at least two secure locations outside Git**. Losing this key permanently prevents Android from upgrading already-installed apps (same package + same signing certificate is Android's upgrade trust boundary).

Base64-encode it without line wraps (`base64 -w0` on Linux, `base64` on macOS):

```bash
base64 -i pr-workspace-release.jks | pbcopy   # macOS
```

Add these four secrets in GitHub **Settings → Secrets and variables → Actions** (never commit them):

- `ANDROID_KEYSTORE_BASE64` — base64 text of the `.jks` file
- `ANDROID_KEYSTORE_PASSWORD` — keystore store password
- `ANDROID_KEY_ALIAS` — key alias (`pr-workspace` above)
- `ANDROID_KEY_PASSWORD` — key password

Also set repository **Variables** (optional, plain public text):

- `UPDATE_REPOSITORY_OWNER` (default: repository owner)
- `UPDATE_REPOSITORY_NAME` (default: repository name)

## 4. Release behavior

- Every push to `main` triggers `.github/workflows/release.yml` independently (no cancel-in-progress concurrency group).
- Unit tests, lint, and a checksum-verified `gitleaks` secret scan must pass before release.
- `versionCode` = `GITHUB_RUN_NUMBER + VERSION_CODE_OFFSET` (monotonically increasing for the repository; `VERSION_CODE_OFFSET` is an optional repository variable defaulting to `0`, never reset on reruns).
- `versionName` = `${RELEASE_BASE_VERSION}-dev.<versionCode>` (`RELEASE_BASE_VERSION` variable default `0.1.0`), tag `v${versionName}`. Tag's numeric suffix always equals `versionCode` so tag/metadata agreement holds for any offset.
- Releases are created with `gh release create ... --latest=false` (uses workflow `GITHUB_TOKEN` with `contents: write`; refuses to overwrite an existing tag release).
- Release assets have stable names: `app-release.apk`, `release-metadata.json`, `checksums.txt`.
- Releases are non-draft, non-prerelease GitHub Releases. The app selects the **highest `versionCode`** among valid published releases rather than trusting the mutable "latest" flag (an older build finishing late cannot supersede a newer one).

## Release signing certificate fingerprint (verified)

Release `v0.1.0-dev.2` was built by `.github/workflows/release.yml` (run `52004464625`) and signed with your keystore. Its signing certificate SHA-256 fingerprint was independently verified with `apksigner` on the published APK:

- **SHA-256 certificate digest:** `285d7a3a2a5a954ecc0321245a77ebc9ee5dbd8cbc23d68af7d929e3a9e3db87`
- Key size / scheme: 4096-bit RSA, APK Signature Scheme v2 verified (minSdk 26 only requires v2+)
- Signature algorithm/package in published metadata: `com.prworkspace.app`, `versionCode: 2`
- **Devices on `v0.1.0-dev.7` or older:** install `v0.1.0-dev.8` or newer manually once (`https://github.com/artsiom6666/git_app/releases` -> `app-release.apk`, or `adb install -r app-release.apk`). On Android 14/15 those older builds' own `PackageInstaller` Activity `PendingIntent` callback is BAL-blocked during self-update, so an in-app update started from `<= dev.7` silently never opens the system confirmation dialog. Upgrades install in place with the same certificate and keep all workspaces and tokens. From `dev.8` onward, updates are handed off with a Broadcast `PendingIntent` callback (`PackageInstallerResultReceiver`) and a UI **Confirm in Android** fallback.

Every subsequent release **must** use this same certificate. Android's `PackageInstaller` rejects upgrades signed with a different key (`STATUS_FAILURE_INCOMPATIBLE`), which the app surfaces to the user as a signature mismatch message. Verify any new keystore before replacing GitHub secrets.

## 5. Token permissions users need

### GitHub Cloud (fine-grained PAT recommended)

- Metadata: Read
- Pull requests: Read/Write
- Contents: Read/Write (merge and update branch)
- Issues: Read/Write (general conversation comments)
- Commit statuses: Read (optional, for status summary; Checks API is not required)

Organization SSO authorization and fine-grained token resource selection / org approval apply. Classic PATs are also accepted (`repo` scope for private repositories).

### Bitbucket Cloud (personal API token)

Basic auth with Atlassian account email + API token. Create at `https://id.atlassian.com/manage-profile/security/api-tokens` using **Create API token with scopes**, select **Bitbucket** as the app (not Jira), and grant scopes (scopes do not imply one another; `write` does not include `read`):

- `read:user:bitbucket`
- `read:workspace:bitbucket`
- `read:repository:bitbucket`
- `read:pullrequest:bitbucket`
- `write:pullrequest:bitbucket`

`write:repository:bitbucket` and `admin:*` scopes are **not** required (branch sync opens Bitbucket's web UI). These exact scope IDs and a Copy button are also shown on the Add workspace screen. Workspace access tokens use access-token scope names (`repository`, `pullrequest`, `pullrequest:write`).

Workspace access tokens (Bearer + workspace slug) are supported as a secondary auth kind; actions are attributed to the access-token identity and the UI states this explicitly.
