# FlickPane — QA, Security & Real-World Audit

**Auditor:** QA, Security & Real-World Auditor (Phase 4)
**Date:** 2026-12-23
**Reviewed:** `docs/01-architecture-contract.md` v1.2, `receiver/index.html`, `sender/android/` (APK project)
**Revision:** 1.3.1 (2026-12-23) — cleanup release: the legacy non-APK validation path, its guide, every app-bundle artifact, and all store-upload instructions were removed. The project is APK-only and distributed through GitHub. The APK error text for a screenshot above 15 MiB no longer mentions the removed path, so the signed APK is rebuilt as 1.3.1 (versionCode 5); version 1.3.0 remains in `dist/` for history. Evidence rows, Section 1.1, findings H-2/H-3/H-5, M-1/M-2/M-3/M-7, L-1/L-2, checklist notes, and the conclusion were updated.
**Prior revision:** 1.3.0 (2026-12-23) — six-digit room codes (contract v1.2), drag-to-remove bubble, edge-to-edge insets, dark mode. 1.2.0 (2026-12-20) switched the upload host from Litterbox to Catbox (contract v1.1); 1.1.0 replaced AccessibilityService with MediaProjection. The 1.0.0–1.3.0 APK artifacts remain in `dist/`.
**Verdict:** The design remains sound for its stated purpose (fast, low-sensitivity screenshot relay with zero accounts), with one deliberate, documented security trade-off: six-digit room codes have only 1,000,000 possibilities (≈19.93 bits) and are guessable by scanning. Both surfaces warn about this and **New room** rotates the room; sensitive screenshots remain out of scope. The remaining gap is physical-device verification: the full functional path (6-digit room, real Catbox upload, ntfy signal, receiver auto-download, drag-to-remove, dark mode, status-bar insets) was exercised on 1.3.0 on an Android 17 (API 37) emulator only; 1.3.1 changes only one error string and version metadata, and no physical phone was attached. The test Catbox file is a low-sensitivity emulator home-screen screenshot.

---

## 1. Evidence Collected During the Audit

| # | Check | Method | Result |
|---|---|---|---|
| 1 | ntfy.sh publish and SSE wire format | Live `curl` publish to a fresh random room while streaming `/sse` | Pass. `open` frame followed by a `message` frame whose JSON carries `event`, `time`, `topic`, and `message` (a bare https URL; the original sample used `https://litter.catbox.moe/example.png`, and the frame shape is unchanged for Catbox links), with `Access-Control-Allow-Origin: *`. |
| 2 | ntfy.sh backlog replay on reconnect | Reconnected to the same room with default `/sse` and with `/sse?since=none` | Pass. Neither replay returned the earlier message; the receiver uses the explicit `since=none` form. |
| 3 | ntfy.sh browser publishing | ntfy documentation review | Confirmed: ntfy.sh rejects publishing from web pages (HTTP 403), regardless of CORS mode. The receiver never publishes from the browser; **Run test simulation** is local only. |
| 4 | Catbox API from the build environment | `curl -F reqtype=fileupload -F fileToUpload=@probe.png https://catbox.moe/user/api.php` with a 74-byte generated PNG; then `GET` and `OPTIONS` on the returned file with `Origin: https://flickpane.netlify.app` | Pass. Upload answered HTTP 200 with the bare URL `https://files.catbox.moe/24888d.png`. `GET` returned HTTP 200, `Content-Type: image/png`, `Content-Length: 74`, `Access-Control-Allow-Origin: *`, `Access-Control-Allow-Methods: GET, HEAD`; `OPTIONS` returned 405, which does not matter because the receiver's GET is a CORS simple request. A GET with no file path returned HTTP 200 with an empty body. **History:** the legacy Litterbox endpoint returned HTTP 412 `No file!` and then HTTP 403 HTML from this environment, and later HTTP 500 from the emulator; it is no longer used. |
| 5 | Receiver in headless Chromium (`file://` and local HTTP), v1.3.x | Playwright at 1400 px; light system, manual dark toggle, system-dark default, reload persistence, 6-digit room validation/join, legacy stored-room replacement, simulation download, and a separate `file://` dark-system smoke test | Pass. Initial room matched `^\d{6}$`; header read `contract v1.2`; a 5-digit code and foreign URL were rejected with inline errors; `482913`, `flick-654321`, and `https://ntfy.sh/123456/sse?since=none` normalized to six-digit rooms; a stored legacy `flick-…` code was replaced by a fresh 6-digit code; light body `rgb(241,240,231)`, dark body `rgb(13,24,32)`, dark desk controls `rgb(21,36,45)`, and the tested button text stayed `rgb(19,34,43)` on orange; the Dark mode switch stayed on after reload; a manually saved Light preference beat system dark; system dark with no saved preference started dark; no page errors and no horizontal overflow in either theme. The `file://` smoke test generated a 6-digit room in dark system mode and toggled to light with zero page errors. Historical 1.2.0 check: room generated (`flick-` + 24 chars), EventSource reached **Listening**, no page errors, no horizontal overflow at 390 px. |
| 6 | Automatic save via Blob + hidden anchor | Real `flickpane-test-*.png` download captured to disk | Pass. Test simulation on the v1.3.x receiver produced a valid 116,890-byte PNG, row status **Saved to Downloads**, preview thumbnail shown, **Save again** and multi-download note working. (Earlier 116–119 KB PNG runs used the same code path.) |
| 7 | Mocked network success and fallbacks (host-era test) | Playwright route interception for the old `https://litter.catbox.moe/*` host with CORS headers | Pass on the pre-Catbox build. Valid PNG → auto-saved. HTTP 404, `text/html` body, and aborted CORS request each became **Manual download** with a working **Direct Download / Open in New Tab** link and a specific reason. The same fetch/fallback code path is unchanged; rows 15 and 16 exercise the real Catbox host. |
| 8 | Live signaling through the real receiver, including hostile payloads (host-era test) | Five payloads published via ntfy `X-Cache: no`: `<img onerror>`, quoted-attribute URL, `HTTPS://litter.catbox.moe.evil.example/a.png`, `http://litter.catbox.moe/abc123.png`, `https://litter.catbox.moe/abc.png?x=1` | Pass on the pre-Catbox build. Script payload and whitespace-breaking payload rejected; every other payload classified **External link**, never auto-fetched; `window.__xss` stayed undefined; every rendered link had `target="_blank"`. Under the Catbox rule those legacy `litter.catbox.moe` links are likewise never auto-fetched; row 15 confirms one is classified **External link**. |
| 9 | Receiver state flows | Playwright: auto-download off/on, sound toggle, dark-mode toggle, clear list, invalid join, custom join, reload persistence, offline/online, new room | Pass. Persistence (including room and dark-mode preference), reconnect (`Reconnecting` → **Listening** after offline/online), list clearing, and room rotation behaved as specified. v1.3.x specifically re-verified 6-digit join normalization, legacy-prefix/URL handling, invalid-code rejection, legacy stored-room replacement, and both theme toggle paths (Evidence row 5); hostile-payload and mocked-fallback rows 7–8 were run on the same unchanged fetch/sanitization paths in the Catbox/host era. |
| 10 | Android APK project (1.3.1) | Gradle 8.9 wrapper + JDK 17 + Android SDK 35: `assembleDebug`, `assembleRelease`, `testDebugUnitTest`, `lintDebug` | Pass with 0 errors. Signed release APK: 1,877,106 bytes, SHA-256 `af9c56189255a82dc73da4ceb564e44032953ebab5934ae8a69318b0f6862bd3`, copied to `dist/FlickPane-1.3.1-release.apk`. 11 of 11 JVM tests pass; lint reports 0 errors and 6 warnings. The project is APK-only; no app bundle is built or stored. The 1.0.0, 1.1.0, 1.2.0, and 1.3.0 APK artifacts remain in `dist/` unchanged (1.3.0: 1,877,150 bytes, SHA-256 `e7991bdab28aaf42333ec166b1853b454b387c8e16a428f2bc3da42d8115784c`). Details in Section 1.1. |
| 11 | Physical Android behavior | Real phone, OEM skin, mobile network | **Not executed in this environment.** Covered by the 15-item checklist in Section 3. |
| 12 | Play Protect browser-install block | Google Play Protect developer guidance and Android developer-verification FAQ review | Confirmed for 1.0.0: the sensitive-data block applies to APKs delivered by internet-sideloading sources (browser, messaging app, file manager) that declare `ACCESSIBILITY`; signing or code changes did not remove it. Addressed in 1.1.0 and later by removing the accessibility service entirely: the APK declares no `ACCESSIBILITY`, SMS, or notification-listener access, so the sensitive-data trigger no longer applies. ADB remains documented as an alternative for any ordinary installer refusal. No permission was added to work around the block. |
| 13 | Android 14 emulator MediaProjection end-to-end (1.1.0, Litterbox era; history) | `adb install --no-streaming -r` of the 1.1.0 release APK over the installed 1.0.0 release, UI automation, `dumpsys`, screenshots | Pass through the Litterbox upload request. The upgrade kept the release signature and installed in place. Tapping **Start FlickPane** opened the system consent dialog; approving started a foreground service with `types=00000020` (`mediaProjection`) and showed the bubble. Tapping the bubble over FlickPane and over the home screen ran hide → fresh-frame capture → JPEG encode → Litterbox upload, which returned HTTP 500 from the emulator and produced the app's "Litterbox is having trouble (HTTP 500)" toast; the bubble returned to idle. Rotating to portrait resized the VirtualDisplay and a further tap again reached the Litterbox upload. **Stop FlickPane** ended the service and `dumpsys media_projection` showed no active projection. The next Start showed the consent dialog again. Changing the room code while live updated the notification and UI, showed no new consent dialog, and the next tap reused the projection. No accessibility service was enabled or installed (`enabled_accessibility_services` null). **Not verified:** the uploaded image bytes (Litterbox returned HTTP 500, so no URL or signal was produced), external stop via the status-bar chip or lock screen, and any physical phone. |
| 14 | Hosted receiver at `https://flickpane.netlify.app/` (pre-Catbox deployment; history) | `curl` header and body comparison against `receiver/index.html`; Playwright Chromium with real ntfy.sh signaling and a mocked Litterbox response | Pass at the time of test. The deployed page was the Litterbox receiver; it must be re-uploaded with the updated Catbox `receiver/index.html` before it auto-downloads 1.2.0 links (until then Catbox links appear as click-to-open external links). The deployed body is `receiver/index.html` (80,574 bytes) plus a Netlify-injected HTML comment and a same-origin `/.netlify/scripts/hud` script tag; the page's CSP (`script-src 'unsafe-inline'`) blocks that injected script, which produces one harmless console message and no page error. The page reached **Listening** with a generated `flick-` room, kept the same room after reload, and **Run test simulation** auto-downloaded a valid 116,629-byte PNG. A real `POST https://ntfy.sh/<room>` with `X-Cache: no` and `https://litter.catbox.moe/livehostcheck001.png` arrived in the tray as **From phone** and auto-downloaded 124 bytes identical to the mocked image. Because real Litterbox is blocked from this environment, the image fetch used Playwright route interception returning a PNG with `Access-Control-Allow-Origin: *`; the live Litterbox fetch itself was not re-verified. |
| 15 | Catbox end-to-end: updated receiver and Android 1.2.0 on Android 14 emulator (history) | (a) Updated `receiver/index.html` in Playwright Chromium with real ntfy.sh publish of the real Catbox URL `https://files.catbox.moe/24888d.png`. (b) Installed `dist/FlickPane-1.2.0-release.apk` over 1.0.0 with `adb install --no-streaming -r`, cleared app data, granted overlay/battery/notifications, joined the receiver's room, tapped **Start FlickPane**, approved the consent dialog, pressed Home, tapped the orange bubble on the home screen, and waited for the receiver's download. | Pass. (a) The receiver auto-downloaded 74 bytes identical to Catbox's copy, row status **Saved to Downloads**; a legacy `https://litter.catbox.moe/q29poh.png` signal on the same room appeared as **External link** and was not fetched; no page or console errors. (b) The app showed `v1.2.0`, the foreground service ran with `mediaProjection` type, and `dumpsys media_projection` listed `(com.flickpane.sender, uid=10062): TYPE_SCREEN_CAPTURE`. After the bubble tap the receiver auto-downloaded `z3fkmw.jpg` (18,687 bytes, valid JPEG) in 3.1 s; the browser requested `https://files.catbox.moe/z3fkmw.jpg`, the host copy was byte-identical to the download, and the captured emulator home screen did not contain the bubble. The uploaded test image is public at that Catbox URL. |
| 16 | v1.3.0 end-to-end: 6-digit room, drag-to-remove, insets, dark mode, live capture on Android 17 (API 37) emulator | Installed `dist/FlickPane-1.3.0-release.apk` on a fresh 1080×2340 / 440 dpi Google Play x86_64 AVD; granted overlay, notifications, and battery exemption through the app flow; screenshots and `uiautomator` dumps in light and dark mode; toggled the header **Dark** button; typed `482913` with `input text`, saved it; started capture and approved the system consent dialog; sent a synthetic drag with `input motionevent` into the bottom strip, captured mid-drag, released; started again, approved, pressed Home, tapped the bubble; a Playwright receiver joined room `482913` and listened for the download. | Pass. Light screenshot: status-bar time at top, masthead starts below it (header button top edge y=219 px) with `v1.3.0` and **Dark**; dark screenshot after tapping **Dark**: dark paper/card colors, white status-bar icons, header button reads **Light**, and the choice survived reinstall; the 6-digit hint and numeric keypad appeared, **Save room** accepted `482913`, and **Sending to 482913** appeared. Mid-drag screenshot: bubble turned red with a paper cross in the bottom-right corner and a **Drop here to remove bubble** chip appeared at bottom center. After release: `dumpsys activity services` had no `FlickPaneBubbleService`, `dumpsys media_projection` had no active projection, the screen had no bubble, and the toast read **Bubble removed. Start FlickPane in the app to bring it back.** Dragging the restored bubble to the left-middle and releasing above the zone snapped it to the left edge with the service still running. Second Start showed the consent dialog again; after approval and bubble tap, the receiver (room `482913`, state **Listening**) auto-downloaded `axpj45.jpg` (172,249 bytes, valid JPEG) from `https://files.catbox.moe/axpj45.jpg`, with row detail **Handed to the browser … Saved to Downloads**; a direct `GET` of the Catbox URL returned HTTP 200, `Content-Length: 172249`, `Access-Control-Allow-Origin: *`, and the same SHA-256 (`ddefbd36127144d4bd3689dbe4bfc551e6b773f454eb0dcdf3b812c5d225e658`) as the receiver download. The captured frame did not contain the bubble. No accessibility service was present. The test upload is public at that Catbox URL. |

### 1.1 Android Build and Unit-Test Result

Toolchain used: Temurin JDK 17.0.21.1, Gradle 8.9 wrapper, Android Gradle Plugin 8.7.3, Kotlin 2.0.21, Android SDK Platform 35, Build-Tools 35.0.0. Release signing uses a local upload key at `sender/android/signing/flickpane-release.jks`, configured by the git-ignored `sender/android/keystore.properties`; certificate SHA-256 is `50:E6:49:27:A7:68:5E:3C:86:97:C3:8A:D6:8A:CC:25:D3:E4:6A:17:07:45:09:E4:DC:10:9F:D4:39:36:65:5C`.

| Check | Command | Result |
|---|---|---|
| Debug APK | `./gradlew assembleDebug` | **BUILD SUCCESSFUL**. `app-debug.apk`, 6,569,659 bytes, debug-signed; install over ADB for development only. Not shipped in `dist/` because it uses a different key from the release build. |
| Release APK with R8 | `./gradlew assembleRelease` | **BUILD SUCCESSFUL**. `dist/FlickPane-1.3.1-release.apk`, 1,877,106 bytes, SHA-256 `af9c56189255a82dc73da4ceb564e44032953ebab5934ae8a69318b0f6862bd3`; `apksigner verify` passes with APK Signature Scheme v2 and certificate `CN=FlickPane Release, O=FlickPane, C=TR` (RSA 4096, SHA-256 `50:E6:49:27:...:65:5C`); `zipalign -c -P 16 -v 4` passes; `unzip -t` reports no errors. Version 1.3.1 was not re-run on an emulator (it changes only one error string and version metadata from 1.3.0, which was installed over a same-key build and kept the saved room `482913`, bubble position, and dark-mode preference). |
| ADB installer script | `install-via-adb.ps1` static check | Pass. The default APK path was updated in all three places to `dist\FlickPane-1.3.1-release.apk`; the file exists and resolves. The installer logic (push-first `adb install --no-streaming -r`, no automatic uninstall) is unchanged from the 1.2.0 script run recorded in the prior revision. No physical phone was attached. |
| JVM unit tests | `./gradlew testDebugUnitTest` | **11 tests, 0 failures, 0 errors, 0 skipped** (`FlickPaneConfigTest`). Covers six-digit room validation (`000000`, `482913`, `999999` accepted; wrong lengths, letters, spaces, hyphens, legacy long codes rejected), CSPRNG generation format and boundary values (`000000`/`999999`), normalization of bare codes, legacy `flick-` prefix, and pasted ntfy URLs, rejection of foreign hosts and malformed input, accepted `https://files.catbox.moe/` URLs, rejection of legacy `https://litter.catbox.moe/` links, `https://catbox.moe/` page and API URLs, error text, HTML, wrong scheme/host/port/credentials, query, fragment, path traversal, bad path starts, oversized responses, publish URL construction, and upload filename shape. |
| Android Lint | `./gradlew lintDebug` | **0 errors, 6 warnings**: `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` Play policy (documented; this app is sideloaded), four "newer dependency available" notices for intentionally pinned versions, and an `ObsoleteSdkInt` note about `mipmap-anydpi-v26` (the qualifier is required by AAPT for adaptive-icon XML; removing it breaks resource linking). An unused-color warning introduced by the dark palette was removed before the final build. |
| Packaged manifest and service metadata | `aapt2 dump xmltree`, `aapt2 dump permissions`, `aapt2 dump badging`, and a dex string scan on the release APK | Package `com.flickpane.sender`, versionCode `5`, versionName `1.3.1`, label `FlickPane`, application class `com.flickpane.sender.FlickPaneApp` (applies saved day/night mode before the activity starts). One activity (`MainActivity`) and one service (`FlickPaneBubbleService`, `exported=false`, `foregroundServiceType=0x00000020` = `mediaProjection`). No accessibility service and no `BIND_ACCESSIBILITY_SERVICE` in the manifest or dex. Permissions unchanged: `INTERNET`, `SYSTEM_ALERT_WINDOW`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MEDIA_PROJECTION`, `POST_NOTIFICATIONS`, `VIBRATE`, `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`, plus AndroidX's signature-level `DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`. The dex string scan found `catbox.moe/user/api.php`, `files.catbox.moe`, and `FlickPaneApp`, and zero occurrences of `litterbox.catbox.moe`, `litter.catbox.moe`, `Litterbox`, or the name of the removed automation guide. |
| Runtime UI and device behavior | Android 17 (API 37) emulator and physical phone | **Physical-device behavior not executed.** No physical Android phone was attached. Version 1.3.1 differs from the emulator-tested 1.3.0 only in one oversized-screenshot error string and version metadata (no capture, upload, signaling, overlay, or theme code changed). On the Android 17 emulator the 1.3.0 release launched with its masthead below the status bar in light and dark themes, toggled to dark with the header button, saved room `482913`, accepted `482913` through the six-digit numeric input, showed the red drop-to-remove target while dragging, removed the bubble and ended the service/projection on release, snapped the bubble to the left edge when released above the zone, and then completed the real Catbox → ntfy → receiver auto-download path (Evidence rows 5, 9, 16). The 1.2.0 upgrade test, rotation, live room change, Stop, and re-consent were exercised earlier with the same capture code (rows 13 and 15). OEM keep-alive, the projection-stop chip/lock-screen path, and physical-phone checks remain for Section 3. |

---

## 2. Key Findings

Severity scale:

- **High** — can block the core flow, leak content beyond the intended bearer, or silently lose/duplicate transfers on common devices.
- **Medium** — degrades reliability or security in realistic conditions and needs a product-level mitigation.
- **Low** — limited impact, hardening opportunity, or maintenance risk.

| Severity | Count | Finding IDs |
|---|---|---|
| High | 4 | H-1, H-3 to H-5 |
| Medium | 7 | M-1 to M-7 |
| Low | 3 | L-1 to L-3 |

---

### High Severity

#### H-1. CORS blocks on Catbox links break silent auto-download

**Issue.** The receiver fetches `https://files.catbox.moe/<file>` from the page's own origin (`file://`, `localhost`, or a static host such as `https://flickpane.netlify.app`). If Catbox, a proxy, an extension, or enterprise policy omits `Access-Control-Allow-Origin`, returns a redirect, or the origin is treated as opaque, `fetch()` rejects with a `TypeError`. Without handling, the screenshot would be marked downloaded even though no file arrived, or the page would throw an unhandled rejection.

**Root Cause.** Automatic saving requires a cross-origin `fetch` to read the image bytes into a `Blob`. A plain `EventSource` subscription is allowed by ntfy's wildcard CORS, but reading Catbox bytes is a second, independent CORS decision that FlickPane does not control. Browser privacy modes, `file://` origin quirks, corporate TLS inspection, and Catbox's own edge rules can all change that decision.

**Concrete Fix (implemented in `receiver/index.html`).**
- Use `fetch(url, { mode: "cors", credentials: "omit", cache: "no-store", redirect: "error", signal })` with a 30,000 ms timeout and a 25 MiB cap.
- Treat every non-success outcome — CORS `TypeError`, timeout, non-2xx, wrong content type, redirect, empty/oversized body, Blob or anchor error — as a **Manual download** row with the exact button label **Direct Download / Open in New Tab** (`target="_blank"`, `rel="noopener noreferrer"`). The download queue continues; no uncaught error escapes.
- Keep **Save again** for already-cached Blobs and **Copy link** on every URL row, so the user has a path forward even when auto-save is blocked.
- Verified with mocked CORS success, HTTP 404, `text/html`, and aborted request (Evidence row 7) and with a real `https://files.catbox.moe/` file that returned `Access-Control-Allow-Origin: *` and auto-saved byte-identically (Evidence rows 4, 15, and 16).

**Residual risk.** A manual link still depends on the browser reaching `files.catbox.moe`. The receiver cannot force a cross-origin download attribute to save silently; in most browsers it opens the image in a new tab where the user can save it.

---

#### H-2. (Removed in 1.3.1) Legacy automation-guide validation path

The earlier non-APK validation path and its finding were removed in 1.3.1 together with its guide directory under `sender/`. FlickPane is APK-only; finding IDs H-3 to H-5 and the remaining sections keep their original identifiers.

---

#### H-3. Invalid Catbox responses and size limits can publish broken links

**Issue.** Catbox can answer `200` with a direct URL, or it can answer with an error body, an HTML page, a rate-limit or size error, a 5xx page, or a truncated body. If a sender forwarded any of those strings to ntfy.sh, the receiver would show junk or a false error row, and the user would believe a screenshot was on its way when it was not. A 45-second timeout could also have already created a remote file, making blind upload retries a duplicate generator.

**Root Cause.** Catbox has no JSON envelope and no stable machine-readable error schema. Its responses mix a bare URL with plain-text errors and HTML, and its public endpoint can rate-limit or reject requests. Mobile uplinks and large PNG screenshots make timeouts and size errors realistic.

**Concrete Fix.**
- **Contract and APK (`FlickPaneConfig.validateCatboxResponse`):** require HTTP 2xx; cap the response at 2,048 bytes while reading; ASCII-trim; reject whitespace, control characters, quotes, angle brackets, and backslashes; require the exact regex `^https://files\.catbox\.moe/[A-Za-z0-9][A-Za-z0-9._-]{0,127}$`; reject `..`; parse the URI and require scheme `https`, exact host `files.catbox.moe`, no port, user info, query, or fragment. Anything else — including `https://catbox.moe/` page URLs and legacy `https://litter.catbox.moe/` links — is a failure and is never signaled.
- **APK upload path:** JPEG quality 90, hard 15 MiB cap, one upload attempt, connect 15 s / write 30 s / read 20 s / overall 45 s, and specific HTTP 403/412/413/429/5xx messages (`CatboxClient.kt`).
- **Receiver:** any non-2xx fetch or non-image content type falls back to a clickable link with the HTTP status or content-type reason.

**Residual risk.** The live Catbox success path is confirmed (Evidence rows 4, 15, and 16). The validation rule is strict enough that a legitimate format change at Catbox would fail closed (nothing sent) rather than forwarding an unsafe string; any such change will require a contract update.

---

#### H-4. ntfy.sh rooms and Catbox links are public bearer secrets; Catbox links do not expire

**Issue.** FlickPane has no accounts and no backend, so it cannot offer private channels. Anyone who learns the room code can subscribe to the ntfy.sh topic, read every Catbox link, and publish links of their own into the receiver's tray. In v1.3.0 the product owner explicitly requested six-digit room codes, so the entire code space is only 1,000,000 values (≈19.93 bits); a stranger can guess or scan it, and random collisions become possible across many rooms. Anyone who obtains a Catbox URL can open the screenshot until the file is removed; Catbox links do not expire on their own, and FlickPane uploads anonymously and cannot delete them. The room code is displayed on a desktop page that users may share on streams or support calls, and ntfy.sh logs topic names and IP addresses for operation.

**Root Cause.** The zero-account requirement makes the room name the only credential, and both third-party relays treat it that way. ntfy.sh topics are unencrypted and public by design; Catbox is an anonymous public file host that retains files until removal. The v1.3.0 six-digit requirement directly reduces room entropy from the previous 124-bit default and is an accepted product trade-off for typing convenience, not a security improvement. There is no end-to-end encryption and no FlickPane-controlled deletion or expiry.

**Concrete Fix.**
- **Six-digit rooms with explicit warning (v1.3.0, contract v1.2):** exactly `^\d{6}$`, leading zeros kept, generated uniformly from 1,000,000 values with a CSPRNG (web: `crypto.getRandomValues` with rejection sampling; APK: `SecureRandom.nextInt(1_000_000)`). The receiver and APK both state in the UI that a 6-digit code can be guessed and that **New room** should be pressed if anything unexpected arrives. Legacy `flick-` codes are invalid on the wire; normalizers strip a pasted legacy prefix before checking the six digits.
- **Minimize and un-cache the signal:** the ntfy message contains only the validated URL, with `X-Cache: no` so ntfy.sh does not keep it in its 12-hour cache; the receiver subscribes with `since=none` so old links are not replayed.
- **Blast-radius limits in the receiver:** auto-fetch is allowlisted to exact `https://files.catbox.moe/<file>` HTTPS URLs; all other URLs require a click and display the destination host; all untrusted text uses `textContent`; CSP limits connections to `https://ntfy.sh` and `https://files.catbox.moe`; links are `noopener noreferrer`.
- **Permanent-link warnings everywhere it matters:** receiver Good-to-know list, pass warning, and footer, APK intro, room helper, and footer, and contract Sections 2, 3, and 8 all state that Catbox links are public and stay online until the file is removed through Catbox, that FlickPane has no delete function, and that six-digit rooms are guessable. **New room** rotates the room immediately and stops new deliveries to the old tray; links already published remain live at Catbox.

**Residual risk (accepted for v1.3.0).** The six-digit namespace is fast to brute-force: an eavesdropper can subscribe to or scan many rooms, inject nuisance rows, trigger browser download prompts for valid Catbox links, or try to social-engineer a click on an external link. Random room collisions are possible (birthday bound), and rotation stops new deliveries to the old room but does not revoke links already published to Catbox or un-subscribe an attacker who keeps listening to the old topic. Content confidentiality cannot be guaranteed without a backend or encryption, so sensitive screenshots are explicitly out of scope and permanent public retention makes that warning stricter than under Litterbox.

---

#### H-5. Android OEM background management can kill the bubble, the foreground service, or the screen capture session

**Issue.** On Xiaomi/HyperOS, Samsung One UI, and Oppo/OnePlus/Realme ColorOS, the floating bubble, the foreground service, or its MediaProjection session can be frozen or killed after the screen is locked, after a swipe-away from Recents, or during long idle periods. When this happens, tapping the bubble does nothing, or the step fails with the toast "Screen capture is not active. Open FlickPane and tap Start FlickPane." (In 1.0.0 the equivalent failure was an unbound accessibility service.)

**Root Cause.** Android Doze and per-OEM battery managers go beyond AOSP rules. A foreground service reduces but does not eliminate this risk. The MediaProjection session lives inside that foreground service, so if the process is killed the capture session ends with it. Users often install the app and never visit vendor-specific autostart or battery screens. In addition, the system itself ends a projection on lock screen (Android 14+) or from the Android 15 QPR1+ status-bar chip; after any such stop the user must tap Start and approve a new consent dialog.

**Concrete Fix.**
- **APK:** a foreground service with a low-importance ongoing notification, a one-tap **Stop** action, and `foregroundServiceType="mediaProjection"`; a live "Unrestricted battery" checklist row that launches the system exemption dialog; `START_NOT_STICKY` to avoid crash-restart loops; OEM-specific instructions for Xiaomi, Samsung, and Oppo/OnePlus/Realme on the setup screen, plus an app-details shortcut (`MainActivity.kt`, `FlickPaneBubbleService.kt`).
- **Detection:** when a tap cannot capture because the projection is gone, the user gets an explicit message instead of a silent no-op. When the system stops the projection, `MediaProjection.Callback.onStop()` releases the capture resources, clears any pending capture, shows a toast, removes the bubble, and stops the service.

**Residual risk.** Some vendor builds still kill services regardless of settings. Checklist items 4 and 12 in Section 3 exist specifically to measure this on the target phone.

---

### Medium Severity

#### M-1. An offline PC loses the transfer, while Catbox links never expire

**Issue.** If the PC is asleep, offline, or the browser tab is closed when the phone publishes, the signal is not cached (`X-Cache: no`, `since=none`), so the screenshot never reaches the tray. The file itself stays on Catbox indefinitely. If a Catbox file is later removed, auto-save or the direct link returns HTTP 404/410. Because links do not expire, a leaked Catbox link stays usable until the file is removed, and FlickPane cannot delete it.

**Root Cause.** Permanent anonymous public storage plus fire-and-forget signaling is the price of having no server and no queue. Caching the signal on ntfy.sh was intentionally rejected because it would leave bearer links in a third-party cache for 12 hours and replay stale links.

**Concrete Fix.**
- Receiver keeps the row after a 404/410 with the message "Catbox answered HTTP 404. The link may be wrong or the file may have been removed." and still offers **Copy link** and a direct link so the user can verify.
- **Good to know**, the footer, the contract, and the APK room helper state that Catbox links do not expire and stay online until the file is removed through Catbox; the receiver and APK both warn against sensitive screenshots.
- The APK copies the already-uploaded URL to the clipboard if signaling fails, so an ntfy outage does not also lose a valid upload.
- The receiver reconnects automatically after sleep or network changes (3 s, 6 s, 12 s, 30 s cap with jitter, plus immediate retry on the `online` event).

**Residual risk.** A screenshot taken while the PC is offline is unrecoverable from the tray once the phone's clipboard is cleared; the file remains on Catbox, and the user can recover the link only if it was copied. Users who need offline delivery or private retention need a backend, which is out of scope.

---

#### M-2. ntfy.sh rate limits, transient failures, and the browser publishing block

**Issue.** ntfy.sh's documented defaults are about 60 requests in a burst with refill of one per 5 seconds per visitor, 250 messages per day, and 4,096 bytes per message; a shared household or carrier NAT can hit these. Publishing can also fail transiently. Separately, ntfy.sh rejects all publishing from web pages, so a browser-based "send test" button would always fail with HTTP 403.

**Root Cause.** The design depends on a free public relay with per-visitor abuse limits keyed to IP address. Its web-publish block is an anti-abuse measure that a `no-cors` fetch cannot bypass.

**Concrete Fix.**
- Signal bodies are short bare URLs (about 40–50 bytes for a real `https://files.catbox.moe/<id>.<ext>` link), never JSON, titles, or metadata.
- APK `NtfySignaler`: 8 s per-attempt deadline, up to 3 total attempts, retries only on network errors, 408, 429, and 5xx; 1 s then 2 s backoff; `Retry-After` honored up to 5 s; other 4xx fail immediately. If all attempts fail, the URL is copied to the clipboard and the user is told.
- Receiver **Run test simulation** is explicitly local-only, and **Manual ping** gives `curl.exe` and PowerShell commands for testing the real ntfy path. The UI explains why browsers cannot publish.

**Residual risk.** The 250-message daily limit can be exhausted on a shared IP; there is no FlickPane quota or fallback relay. Self-hosting ntfy would be the next step for heavy use.

---

#### M-3. Double taps and overlapping runs cause duplicate uploads and screenshot-rate errors

**Issue.** Tapping twice quickly, or tapping during a slow upload, can start two capture cycles. That uploads the same screen twice, triggers Android's `ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT` on 1.0.0, and leaves duplicate rows on the PC. The first tap's screenshot could also include the bubble being re-shown by the second cycle. In 1.1.0 and later the MediaProjection path has no screenshot-interval guard, but a second cycle could still deliver a duplicate or capture the restored bubble.

**Root Cause.** The bubble is an overlay trigger outside the app's activity lifecycle. Without an explicit state machine, every tap is an independent event.

**Concrete Fix.**
- **APK:** 800 ms debounce from the last accepted tap plus a single-flight `busy` lock held for the whole capture → upload → signal cycle. The lock is released only when the cycle delivers, fails, or times out. The bubble is `GONE` during capture, so it cannot be tapped there. The rotating arc signals "working" and extra taps are ignored.
- **Contract:** the 800 ms debounce and 1,000 ms minimum capture spacing are locked values; the 180 ms hide delay and 3 s callback timeout prevent a stuck capture from locking the bubble forever.

**Residual risk.** A user who taps twice more than 800 ms apart during a long upload is still ignored by the APK's busy lock; that is intentional single-flight behavior, not queued capture. Adding a capture queue was rejected for v1 because it complicates ordering and bubble-state feedback.

---

#### M-4. Browsers throttle or block several automatic downloads in a row

**Issue.** After the first automatic download from a page, Chrome and Edge may show an "Allow multiple downloads?" prompt or silently block later automatic downloads. Because the receiver triggers downloads with a hidden `<a download>` click, the browser gives no failure signal to the page. A row could say **Saved to Downloads** while no file exists.

**Root Cause.** Browsers limit automatic downloads to reduce drive-by download abuse, especially from origins without a persistent user grant (`file://` origins are opaque). The click API has no return value and no error event.

**Concrete Fix (implemented in `receiver/index.html`).**
- Each auto-saved row keeps its Blob URL and a **Save again** button for the life of the row (revoked on removal, Clear list, or room change), giving the user a direct user-gesture retry.
- After the second automatic save in a session, the receiver shows a banner explaining that the browser may have stopped one and how to allow multiple downloads or use **Save again**.
- Row wording is honest: "Handed to the browser at 14:31:02. If no file appeared in Downloads, the browser may have blocked the automatic save; use Save again."
- Transfers are downloaded one at a time in arrival order, so rapid signals do not race each other, and every row also retains **Copy link**.

**Residual risk.** The first automatic download from `file://` can be blocked in some browsers or enterprise policies; the button is always present. Reloading the page clears the Blob cache by design, so downloads must be retried before reload.

---

#### M-5. Cross-network transfers and network transitions

**Issue.** Users assume a screenshot tool needs phone and PC on the same Wi-Fi. FlickPane does not: both relays are on the public internet, so phone-on-mobile-data to PC-on-home-Wi-Fi works if both can reach `catbox.moe`, `files.catbox.moe`, and `ntfy.sh`. Failures arise from captive portals, VPNs, DNS filtering, carrier-grade NAT rate limiting, and the PC sleeping or switching networks. The receiver's SSE connection also drops when the PC sleeps.

**Root Cause.** Every hop is an outbound HTTPS connection on port 443 to a public host. No LAN discovery, port forwarding, or inbound firewall rule is involved. Failures are therefore connectivity and middlebox problems, not routing between phone and PC.

**Concrete Fix.**
- No same-network assumption or discovery code; all endpoints are fixed HTTPS URLs.
- Receiver: explicit **Connecting / Listening / Reconnecting** states, manual backoff (3 s, 6 s, 12 s, 30 s with ±20% jitter), immediate retry on the browser `online` event, and a generation counter so late callbacks from a replaced room's EventSource are ignored.
- APK: 15 s connect / 30 s write / 20 s read / 45 s total upload timeouts; separate 8 s signal attempts; specific "No connection", "took too long", and HTTP failure toasts; clipboard fallback if only signaling fails.
- Verified offline → Reconnecting → online → Listening in headless Chromium. Cross-network delivery itself needs the checklist (item 6).

**Residual risk.** Networks that block or intercept one of the two relay domains, or require a captive-portal login, will fail until the user resolves network access. FlickPane performs no certificate pinning by design, so a TLS-inspecting proxy sees traffic.

---

#### M-6. Hostile room payloads: XSS, unsafe schemes, and arbitrary auto-fetch

**Issue.** Anyone with the room code can publish any message to the ntfy topic. A careless receiver could render attacker HTML, create `javascript:` or `data:` links, or automatically fetch arbitrary URLs (turning the PC browser into a request primitive and potentially dropping executable files without a click).

**Root Cause.** The room is public and the SSE payload is untrusted text by definition. The receiver has no authentication to distinguish the real phone from an intruder.

**Concrete Fix (implemented in `receiver/index.html`).**
- Payload must be 1–512 characters after trim, a single token with no whitespace or control characters, and a parsable absolute URL with scheme exactly `http:` or `https:` and no embedded username or password. Everything else is listed as **Rejected** with a short reason and no link.
- Auto-download only for exact `https://files.catbox.moe/<file>` URLs matching the contract regex, with no query, fragment, port, or `..`. External links are never fetched and show the destination host before the user clicks; legacy `https://litter.catbox.moe/` links and `https://catbox.moe/` page links fall into this class.
- All incoming content is rendered with `textContent` and DOM nodes; no `innerHTML` is used for untrusted data. Links are `target="_blank"` with `rel="noopener noreferrer"`.
- Content Security Policy: `default-src 'none'`; scripts and styles inline only; images from `blob:` and `data:`; network connections only to `https://ntfy.sh` and `https://files.catbox.moe`.
- Filenames are sanitized (path separators, control characters, Windows-forbidden characters, leading/trailing dots and spaces, 100-character cap, reserved device names, empty-name fallback) before display or use as a `download` value.
- Verified with hostile payloads in Evidence row 8; no script executed.

**Residual risk.** A determined intruder can still send valid Catbox links (real images) or persuasive external links. The allowlist and visible host limit automatic harm; room rotation stops new deliveries but does not remove files already published to Catbox. Clipboard copy and external-link navigation rely on browser controls, not on the receiver's validation alone.

---

#### M-7. Catbox availability, rate limits, and retention vary by network and are outside FlickPane's control

**Issue.** Catbox is a free anonymous host. A contract probe from the build environment succeeded (upload HTTP 200, file GET with `Access-Control-Allow-Origin: *`) and the emulator E2E upload also succeeded, but VPNs, privacy relays, shared carrier IPs, datacenter ranges, or regional filtering can still be rate-limited or refused. Users may also hit the 200 MB public size limit or a temporary outage. Files stay online until removed through Catbox or by Catbox itself, which differs from the old Litterbox one-hour expiry (the legacy Litterbox endpoint had returned HTTP 412, 403, and 500 during this audit).

**Root Cause.** Catbox is a free anonymous host whose policies and availability are outside FlickPane's control. Automated probes or shared IPs can trigger rate limits or blocks; the permanent file host also means retention is not bounded by FlickPane.

**Concrete Fix.**
- The APK treats any non-2xx or non-URL response as a failure and never signals it (H-3).
- APK maps 403, 413, 429, and 5xx to distinct, actionable messages; `CatboxClient` does not retry automatically, avoiding rapid-fire requests that deepen a rate limit.
- Privacy and dependency notices state that Catbox is a third-party public host with permanent retention until removal and no availability guarantee.

**Residual risk.** A network that blocks Catbox cannot use FlickPane without changing networks or replacing the upload relay in both implementations (receiver and APK). Self-hosting is out of scope for v1. Because FlickPane uploads anonymously, it also cannot delete a file from Catbox.

---

### Low Severity

#### L-1. Screen capture consent and secure-window capture limits

**Issue.** The APK (1.1.0 and later; current 1.3.1) uses MediaProjection, so screen capture works from Android 8.0 (API 26) but requires the system consent dialog each time the user taps **Start FlickPane**. The approval cannot be persisted: Android 14+ ties the projection to one consent token and allows one `createVirtualDisplay()` call per token, and Android 15 QPR1+ lets the user stop it from the status-bar chip or lock screen. The APK also cannot capture secure windows (banking apps, DRM video, some password managers); Android returns a black or failed result by design. (1.0.0 avoided the prompt by using `AccessibilityService.takeScreenshot()` on Android 11+, at the cost of declaring an accessibility service.)

**Root Cause.** MediaProjection has required user consent per session since Android 5.0, with stricter token rules added in Android 14. `FLAG_SECURE` blocks screen capture for accessibility services and MediaProjection alike.

**Concrete Fix.** Start launches the system dialog from `MainActivity`; if the user declines, a specific toast explains that screen capture was not allowed and the service does not start. The setup checklist's **Screen capture** row explains that consent is requested at Start instead of offering a toggle. The capture service starts in `foregroundServiceType="mediaProjection"` before obtaining the projection, registers its `MediaProjection.Callback` before creating the VirtualDisplay, creates the display once, waits for a frame timestamped after the bubble was hidden, and resizes the existing display on rotation or captured-content resize instead of creating a new one. If the system stops the projection, the callback cleans up and the bubble service shows a toast and stops.

**Residual risk.** A user who declines or later stops the projection must tap Start again and re-approve; secure windows still capture black. The system-requested stop path (status-bar chip, lock screen) was not exercised on the emulator and is covered by the checklist.

---

#### L-2. Contract constants are duplicated across the receiver and the APK

**Issue.** Room regex, timing values, Catbox URL regex, and ntfy headers now live in `docs/01-architecture-contract.md`, `receiver/index.html`, and `FlickPaneConfig.kt`. A future edit to one copy can silently break another — for example, changing the room length or boundary behavior only on the web side. The 1.2.0 host switch and the 1.3.0 six-digit room change both had to touch all three in lockstep.

**Root Cause.** The zero-build, single-file receiver and the Kotlin APK cannot import shared code, so the contract is a document rather than a library.

**Concrete Fix.** The contract locks the constants in one numbered section (now v1.2), the receiver and the APK each have a header comment naming contract v1.2, and the APK has JVM tests for six-digit room normalization, generation bounds (`000000` and `999999`), rejection of legacy long codes, Catbox validation (including rejection of legacy Litterbox links), and filename format. Any change requires bumping the contract version in the same change.

**Residual risk.** No automated cross-language conformance test exists yet. A future improvement is generating the constants block for each implementation from a single source and adding a golden-vector test shared by the web page and Kotlin tests.

---

#### L-3. Test Simulation is local-only, and recovery depends on browser and clipboard behavior

**Issue.** **Run test simulation** does not publish to ntfy.sh, because ntfy.sh rejects browser publishing. It therefore verifies the receiver's rendering, sound, Blob creation, and download path, but not the live SSE path. Separately, the **Copy link** and **Paste code** buttons depend on the Clipboard API or the legacy `execCommand` fallback; restrictive browser or Android policies can block either.

**Root Cause.** ntfy.sh's anti-abuse block on web publishing (M-2) and browser security around clipboard access, especially on `file://` pages.

**Concrete Fix.** The receiver labels the simulation accurately and provides real **Manual ping** commands for the SSE path. Copy actions report success and failure inline; if copy fails, the page tells the user to select the text manually, and room codes are selectable. The APK's Paste button reads the clipboard only while the activity is in the foreground, normalizes a copied 6-digit code, legacy `flick-` code, or `ntfy.sh` URL before writing the six-digit value into the numeric field, and shows a specific message when the clipboard is empty or holds no valid code.

**Residual risk.** A user with no terminal on the PC cannot exercise the live SSE path without a phone; they can still confirm **Listening** and use the simulation. Clipboard failures are possible in hardened browsers.

---

## 3. Real-Device Test Checklist

Run these manually on the target phone and Windows PC after installing the APK. All items are Yes/No; any "No" should be logged with the phone model, Android version, OEM skin, and the relevant toast or receiver row text.

| # | Yes/No check | Yes | No | Notes |
|---|---|---|---|---|
| 1 | Does the PC receiver open, generate a six-digit room code (`000000`–`999999`), show **Listening**, and keep the same room after a page refresh? | ☐ | ☐ | Confirm the pass warning says a 6-digit code can be guessed. |
| 2 | Does the phone accept a typed or pasted six-digit code (or pasted ntfy.sh URL / legacy `flick-` code) as valid, reject a malformed code with a clear message, and keep the saved room after the app is closed and reopened? | ☐ | ☐ | On upgrade from 1.2.0, confirm an old long `flick-…` room is cleared and asks for a new 6-digit code. |
| 3 | After granting overlay, battery exemption, and (on Android 13+) notifications, do those checklist rows turn Ready, does the Screen capture row explain that consent is asked at Start, and does tapping **Start FlickPane** show Android's screen capture dialog, after which the bubble appears? | ☐ | ☐ | Declining the dialog must show a toast and leave the bubble off. |
| 4 | With FlickPane live over another app, does one tap hide the bubble, return it before any upload finishes, and produce a screenshot that does **not** contain the bubble? | ☐ | ☐ | |
| 5 | On the same Wi-Fi, does the PC show a new row that moves from **Saving** to **Saved to Downloads**, and does the saved file open as a correct screenshot in Downloads? | ☐ | ☐ | |
| 6 | With Wi-Fi off on the phone (mobile data only) while the PC stays on home Wi-Fi, does a new screenshot still arrive and auto-save within about 15 seconds? | ☐ | ☐ | |
| 7 | When the browser blocks the cross-origin fetch (for example, hardened browser, privacy mode, or blocked Catbox request), does the row switch to **Manual download** with **Direct Download / Open in New Tab**, and does that button open or download the image? | ☐ | ☐ | |
| 8 | With Auto-Download off and Sound alert on, does the next arrival stay **Ready** without saving, does **Run test simulation** play the chime, and do both toggle states survive a page reload? | ☐ | ☐ | |
| 9 | Do two rapid taps on the bubble produce exactly one upload and one row, and is a tap during **Saving** ignored with no second row? | ☐ | ☐ | |
| 10 | After waiting more than 60 minutes, does an old row's Catbox link still open, confirming that Catbox links do not expire, and does a fresh tap still upload and auto-save a new screenshot normally? | ☐ | ☐ | Also confirm a pasted legacy `https://litter.catbox.moe/` or `https://catbox.moe/` link arrives as **External link** and is never auto-fetched. |
| 11 | After clicking **New room** on the PC and saving the new code on the phone, does a new screenshot land only in the new tray while the old room stays empty? | ☐ | ☐ | |
| 12 | After applying the OEM keep-alive steps and locking the phone (or swiping the app from Recents) for at least 15 minutes, does the bubble still capture and deliver on the first tap? | ☐ | ☐ | |
| 13 | Does dragging the bubble into the bottom strip change it to a red cross with a **Drop here to remove bubble** label, does releasing there remove the bubble and end the screen capture session (status-bar indicator gone, service stopped) with the **Bubble removed** toast, and does releasing above the strip instead snap the bubble to the nearest edge and keep it working? | ☐ | ☐ | Also confirm the next Start shows the screen capture consent dialog again. |
| 14 | On a phone with Android 15 or a display cutout, does the app header sit fully below the status bar/clock, and does the bottom of the content stay clear of the navigation bar and keyboard when the room field is focused? | ☐ | ☐ | Rotate the phone and repeat. |
| 15 | Does the receiver's **Dark mode** switch and the APK's header **Dark** / **Light** button switch themes cleanly, follow the system theme before a manual override, and remember the manual choice after reload/restart? | ☐ | ☐ | Check contrast of warnings, buttons, and status pills in both themes. |

### Test data to record with any failure

- Phone model, Android version, OEM skin and build number.
- APK versionName and versionCode.
- PC browser and version; whether the page was opened from `file://` or a local web server.
- Exact toast text, receiver row status and detail text, and the `adb logcat` excerpt around the tap.
- Network path for failure (same Wi-Fi, mobile data, VPN, hotspot).

---

## 4. Audit Conclusion and Release Conditions

**Ready now.**
- The contract v1.2 is complete and internally consistent: six-digit room format and normalization, Catbox endpoint, two-part multipart body, `https://files.catbox.moe/` response validation, bubble dismiss-zone constant, and permanent-link/weak-room privacy rules.
- The v1.3.0 receiver passes 6-digit generation/join/normalization, legacy stored-room replacement, light/dark toggles and persistence, simulated downloads, real ntfy signaling in room `482913`, and byte-identical real Catbox auto-download (`axpj45.jpg`, 172,249 bytes). Earlier hostile-payload, mocked fallback, reconnect, and responsive-layout tests were run against the same code paths.
- The Android project is APK-only: it builds debug and signed R8 release APK artifacts (1.3.1, versionCode 5), passes 11 of 11 contract unit tests, and passes lint with 0 errors and 6 warnings, as recorded in Section 1.1. No app bundle is produced or stored.
- Versions 1.1.0 and later removed the accessibility service and moved screen capture to MediaProjection, so the Play Protect sensitive-data trigger that affected 1.0.0 browser installs no longer applies. ADB (`sender/android/install-via-adb.ps1`, now defaulting to 1.3.1) and ordinary sideloading remain documented for any ordinary installer refusal.
- On an Android 17 (API 37) emulator the 1.3.0 release installed in place with the same key, showed the header below the status bar in both themes, toggled and persisted dark mode, saved room `482913`, showed the red dismiss target while dragging, removed the bubble and ended the service/projection on drop, snapped on a normal drag, and completed the live path: fresh consent, bubble tap, real Catbox upload (`axpj45.jpg`), ntfy signal to room `482913`, receiver auto-download byte-identical to the Catbox host copy, with no bubble in the captured frame (Evidence row 16). Rotation, live room change, Stop, and re-consent were verified earlier on 1.1.0 with the same capture code (row 13). Version 1.3.1 changes only one oversized-screenshot error string and version metadata relative to 1.3.0.
- The hosted copy at `https://flickpane.netlify.app/` still needs to be redeployed with the current `receiver/index.html`; until then it lacks 6-digit rooms, dark mode, and Catbox auto-download.

**Required before calling v1.3.1 "field-proven".**
1. Run checklist items 1–15 on at least one physical Android 8.0+ phone and one Windows PC; record results. Items 3, 13, 14, and 15 cover the consent dialog, drag-to-remove, status-bar/keyboard insets, and dark mode respectively; item 10 covers Catbox permanence and legacy-link rejection.
2. Confirm a real Catbox upload from a phone on Wi-Fi and on mobile data, and confirm the receiver auto-downloads it on the target Windows browser.
3. Confirm that the status-bar chip or lock-screen stop ends the session cleanly with the toast and no orphaned bubble, and repeat overlay dragging and OEM keep-alive on the target phone.
4. Run checklist item 12 on any Xiaomi, Samsung, or Oppo-family phone in the target audience; those are the highest-variance failures (H-5).

**Accepted design limits (not defects).**
- Public room and bearer links: the product promise is zero accounts, so confidentiality is replaced by explicit warnings, no ntfy cache, URL allowlisting, and room rotation. In v1.3.0 the room code is intentionally only six digits (≈19.93 bits) at the product owner's request; it is weak against guessing and scanning, so sensitive screenshots remain out of scope (H-4).
- Catbox links are anonymous, public, and permanent until removed through Catbox; FlickPane has no expiry control and no delete function. There is no offline queue.
- One system screen capture consent prompt per Start on the standalone APK.
- Browser prompts for repeated automatic downloads.
