# OWASP MASVS v2 Level 1 (L1): MARA app self-assessment

- Scope: the MARA technician app (`mobile/`) and its endpoints (`api/mobile.yaml`, `/api/v1/mobile/**`).
- Assessed: 27 Nov 2026, MARA Stage 11 (M-NF-10). Release 0.2.0.
- Method: control by control against the code, the build configuration and the automated tests, plus the manual tests below, which need a rooted Android phone and a jailbroken (or development-signed) iPhone.
- ADRs: 0037 (devices and tokens), 0038 (sync), 0040 (storage), 0042 (telemetry).

Status: ✅ met · ⚠️ met with a documented limitation · ➖ not applicable · ❌ open · 🔲 manual test pending.

## Result

**No open high-severity findings** from the code review and the automated tests. The manual tests M1–M6 on rooted/jailbroken devices are still to run and record (they need the reference devices from the field test). Two low items are accepted (see [Findings](#findings)).

## MASVS-STORAGE

| Control | Status | Evidence |
|---|---|---|
| STORAGE-1: sensitive data stored securely | ✅ | The database is SQLCipher with a 256-bit random key (`AppDatabase.openEncrypted`, refuses an unencrypted file: `database_test.dart`). The key is wrapped by a key derived from the PIN, or kept behind biometrics, in Keystore/Keychain (`KeyVault`, ADR 0037; `key_vault_test.dart`). Photos in the app's private folder (`DevicePhotoFiles`), never in the gallery. Tokens in secure storage only. |
| STORAGE-2: no sensitive data leaks (backups, logs, shared storage) | ✅ | `android:allowBackup="false"`, `fullBackupContent="false"`, data-extraction rules exclude everything; iOS files excluded from iCloud backup (Stage 6). No `print`/`debugPrint` of content; crash reports scrubbed (`crash_reporting.dart`, `crash_reporting_test.dart`); telemetry is numbers only (ADR 0042, `telemetry_test.dart`). Customer PDFs are shared only by the user's explicit share action. |

## MASVS-CRYPTO

| Control | Status | Evidence |
|---|---|---|
| CRYPTO-1: current, strong cryptography | ✅ | SQLCipher 4 (AES-256), PBKDF2/Keystore for the key wrap (`cryptography` package), SHA-256 for report hashes and photo checks; no own algorithms. |
| CRYPTO-2: key management per best practices | ✅ | Keys from the platform's secure random generator (`newDatabaseKey`); never leave the device; deleted with the app's data on revocation (`auth_flow_test.dart` "lost device"). |

## MASVS-AUTH

| Control | Status | Evidence |
|---|---|---|
| AUTH-1: secure authentication and authorisation with the server | ✅ | Device login needs email, password and TOTP (ADR 0037, `MobileDevicesIT`). Access tokens 15 min, rotating refresh tokens; reuse of a refresh token revokes the device. Only SHA-256 hashes of tokens are stored. The workspace and role come from the token and the membership on every request (`MobileAuth.authenticate`); the request never names its workspace. |
| AUTH-2: local authentication per platform best practices | ✅ | PIN (6+ digits) or biometrics release the database key; attempts limited, data deleted after too many (`session_test.dart`); the app locks after 5 minutes in the background. |
| AUTH-3: extra authentication for sensitive operations | ➖ | L2. Signing a report needs the unlocked app; the server checks the hash (ADR 0040). |

## MASVS-NETWORK

| Control | Status | Evidence |
|---|---|---|
| NETWORK-1: secure network traffic | ✅ | HTTPS only in release: Android allows cleartext only in the debug manifest; iOS ATS allows HTTP to local addresses only (simulator); `AppConfig.checkReleaseSettings` refuses a non-HTTPS server in release builds (`config_test.dart`, Stage 11). Server: TLS 1.2+ and HSTS (Caddy, ASVS V9). |
| NETWORK-2: certificate pinning | ➖ | L2; not used (managed certificates rotate; MDM proxies would break). |

## MASVS-PLATFORM

| Control | Status | Evidence |
|---|---|---|
| PLATFORM-1: IPC used securely | ✅ | No exported components besides the launcher activity; no deep links, no content providers; share sheet only for user-chosen PDFs. |
| PLATFORM-2: WebViews used securely | ➖ | No WebViews; legal pages open in the system browser (`externalLauncherProvider`). |
| PLATFORM-3: UI used securely | ⚠️ | Customer data is visible in the app switcher snapshot (no `FLAG_SECURE` / blur). Accepted for L1 (F-M02). Signature preview shows exactly what is signed (M-MO-09). |

## MASVS-CODE

| Control | Status | Evidence |
|---|---|---|
| CODE-1: minimum OS enforced | ✅ | Android 10+ (`minSdk 29`), iOS 16+. |
| CODE-2: app kept up to date | ✅ | `GET /mobile/devices/me/status` returns the minimum and recommended version; below the minimum the app stops syncing and asks for an update (`status_screen_test.dart`, ADR 0038). |
| CODE-3: no known-vulnerable components | ✅ | `flutter pub outdated` reviewed per release; Dependabot for `mobile/pubspec.yaml` (weekly, added in Stage 11); no native SDKs besides Flutter plugins and Sentry. |
| CODE-4: input from untrusted sources validated | ✅ | Server answers parsed into typed DTOs; sync records validated by the server's field policies; QR codes only shown, never scanned. |

## MASVS-RESILIENCE (L2, informational)

Release builds are obfuscated (`--obfuscate --split-debug-info`, `.github/workflows/mobile-release.yml`; symbols kept as workflow artifacts for GlitchTip). No root/jailbreak detection: the threat model (a technician's own phone) doesn't need it, and the database is encrypted with a key the attacker doesn't have.

## MASVS-PRIVACY

| Control | Status | Evidence |
|---|---|---|
| PRIVACY-1: minimal data | ✅ | No location, no contacts, no gallery access, no tracking (ADR 0042, store labels `docs/mara/stores/privacy-labels.md`). |
| PRIVACY-2: no re-identification through telemetry | ✅ | Counters per device and day only; crash reports without messages or user. |
| PRIVACY-3: transparency | ✅ | Privacy notice and the employee information sheet (`/mara/mitarbeiterinformation`, linked in the app menu). |
| PRIVACY-4: user control | ✅ | Data deletion through the employer; revocation deletes local data. |

## Server-side tests of the mobile surface (automated)

| Attack | Expected | Test |
|---|---|---|
| Refresh-token reuse | the device is revoked; all its tokens die | `MobileDevicesIT` |
| Revoked device | 401 `DEVICE_REVOKED` at the next request; the app deletes its data | `MobileDevicesIT`, `auth_flow_test.dart` |
| Tenant B's token on tenant A's records (every mobile operation with an ID) | 404 | `MobileContractIT` (fixtures for tenant B, generated from `api/mobile.yaml`) |
| Technician on an unassigned work order (pull and push) | not delivered; push rejected `NOT_IN_SCOPE` | `SyncIT`, `ReportsSyncIT` |
| Web session cookie on mobile endpoints, bearer token on web endpoints | 401 | `MobileContractIT`, `MobileTelemetryIT` |
| A signature over content the server doesn't hold | refused `HASH_MISMATCH`, alert | `SignaturesIT` |
| Read-only firm pushes | 403, nothing applied | `MaraAddonIT` |
| ZAP active API scan of `api/mobile.yaml` | no FAIL-level alerts | CI job `e2e` (Stage 11) |

## Manual tests (rooted / jailbroken reference devices)

Run with a release build from the release workflow against staging, a test workspace only. Record date, device and result.

| # | Test | Steps | Expected | Result |
|---|---|---|---|---|
| M1 | Database extraction | Root (Magisk) or jailbreak; copy the app's data folder (`/data/data/de.erika.mara/`, iOS app container); try to open the SQLite file with `sqlite3` and `sqlcipher` without the key | Not readable: "file is not a database"; no plain text in `strings` output | 🔲 |
| M2 | Key extraction | With root, dump shared preferences / Keychain items of the app | Only the wrapped key and token blobs; the database key is not usable without PIN or biometrics | 🔲 |
| M3 | Photos and PDFs on disk | List the app's files; search the gallery and Downloads | Photos only in the private folder; nothing in the gallery; PDFs only where the user shared them | 🔲 |
| M4 | Token reuse from a copied device | Copy the token store to a second phone (root), use the refresh token on both | The second use revokes the device; both phones are signed out | 🔲 |
| M5 | Revoked device offline | Revoke in the web app while the phone is offline; bring it online | Next request 401; local data deleted | 🔲 |
| M6 | Scope bypass | With a proxy (mitmproxy, own CA on the rooted phone), change work-order IDs in pull cursors and push mutations to another firm's or an unassigned work order | 404 / `NOT_IN_SCOPE`; nothing changes | 🔲 |
| M7 | Traffic | Proxy without the own CA installed | No connection (TLS fails), no cleartext fallback | 🔲 |

## Findings

| ID | Finding | Severity | Status |
|---|---|---|---|
| F-M01 | A release build with an `http://` server address would have sent traffic in cleartext to a local-network address on iOS (ATS allows local networking) | Low | Fixed: `AppConfig.checkReleaseSettings` (Stage 11) |
| F-M02 | Customer data visible in the app-switcher snapshot | Low | Accepted for L1; backlog (blur on background) |
| F-M03 | Release builds weren't obfuscated | Info | Fixed: release workflow obfuscates and keeps the symbols |

Next assessment: before each major app release, and after any change to sign-in, storage or the sync protocol.
