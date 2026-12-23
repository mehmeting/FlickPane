# FlickPane — Shared System Contract

**Version:** 1.2 (locked) — room codes become exactly six digits; everything else is unchanged from 1.1.
**Date:** 2026-12-23
**Owner:** System Architect
**Applies to:** Web Receiver (`receiver/index.html`), Android APK (`sender/android/`), QA audit.

This document is the single source of truth. The receiver and both sender stages implement it verbatim. If a future change is needed, bump the version here first, then update every consumer.

---

## 1. Product and Architecture

FlickPane sends an Android screenshot to a desktop browser with no FlickPane account, password, login, or FlickPane-operated server. Two public third-party relays are used:

```
Android Sender
  1. Hide floating bubble, wait 180 ms
  2. Capture screenshot, restore bubble
  3. POST multipart image  ──►  Catbox API  ──►  returns https://files.catbox.moe/<id>.<ext>
  4. POST that URL (plain text)  ──►  ntfy.sh/<room>   (header: X-Cache: no)
                                              │
Desktop browser                               │ SSE stream (EventSource)
  5. GET https://ntfy.sh/<room>/sse?since=none ◄┘
  6. Validate the URL, fetch the image, save it through a Blob + hidden <a download>
  7. If fetch is blocked, show "Direct Download / Open in New Tab"
```

- **Sender:** Android only. iOS is out of scope for v1.
- **Receiver:** any modern desktop browser (Chrome, Edge, Firefox on Windows 10/11; Safari 16+ is expected to work).
- **No FlickPane server:** both relays are operated by third parties. See Section 8 for what that means for privacy.
- **Product name in UI:** FlickPane. **Room codes:** exactly six decimal digits, with no prefix.

---

## 2. Room Naming Standard

| Rule | Value |
|---|---|
| Canonical format | Exactly **six ASCII decimal digits** (`0`–`9`). Leading zeros are kept: `000000` through `999999`. |
| Validation regex | `^\d{6}$` |
| Generated default | One CSPRNG integer in `0..999999`, zero-padded on the left to six digits. |
| Entropy of generated code | log2(1,000,000) ≈ **19.93 bits** (1,000,000 possible codes). |
| Random source | Web: `crypto.getRandomValues` on a `Uint32Array` with rejection sampling above `4,294,000,000` (no modulo bias) and modulo `1,000,000`. Kotlin: `SecureRandom.nextInt(1_000_000)`. Never `Math.random`. |
| Separator rule | Digits only. No `flick-` prefix, hyphen, spaces, letters, or symbols. |
| Receiver / sender normalization | Trim, lowercase, strip a pasted `https://ntfy.sh/` prefix, any query/fragment, trailing slashes, and the `/sse` suffix; strip an optional legacy `flick-` prefix; then apply the validation regex. |
| Invalid input | Rejected inline. The current room and connection stay unchanged. |

**Derived endpoints (never store or transmit any other form):**

- Publish (signal): `https://ntfy.sh/<room>`
- Subscribe (SSE): `https://ntfy.sh/<room>/sse?since=none`

**Why six digits (accepted trade-off):** a six-digit code is short enough to read from a PC screen and type on a phone without mistakes, which was the product requirement for v1.3.0. The cost is explicit: six digits carry only about 19.93 bits, so the ntfy topic name is **not** a strong password. Strangers can guess or scan the space of one million codes, and a random collision is possible over time. The receiver shows a warning, the APK helper repeats it, and **New room** rotates immediately. Do not use FlickPane for sensitive screenshots; Catbox links are permanent and public.

**Legacy codes:** `flick-` plus 20–32 characters from contract v1.0/v1.1 is no longer a valid room. Normalizers accept a pasted `flick-482913` as `482913` for convenience, and a stored old long code is treated as invalid so the receiver generates a fresh six-digit code. Old ntfy topics are not migrated.

**Custom room rule:** a joined room must be exactly six digits; leading zeros are preserved. Codes such as `000000` pass the format check and work, but they are trivially guessable; the UI generates a random code by default.

**Room rotation:** generating a new room immediately closes the old SSE stream, clears the transfer list and seen-message IDs, persists the new code, and opens a fresh stream. Old rooms remain subscribable by anyone who knows them, so rotation is the only revocation mechanism.

---

## 3. Catbox Upload Contract

### 3.1 Request

- **Method and URL:** `POST https://catbox.moe/user/api.php`
- **Body encoding:** `multipart/form-data` with exactly these two parts:
  - `reqtype` = `fileupload`
  - `fileToUpload` = the screenshot file bytes, with a safe filename and `image/jpeg` content type
- **Headers:** none beyond what the HTTP client generates (notably, do not set `Content-Type` manually; the client must add the boundary). No API key, no cookies, no auth. FlickPane does not send a `userhash`, so uploads are anonymous.
- **Filename rule (sender):** `[A-Za-z0-9._-]{1,80}` only. The APK generates `flick-yyyyMMdd-HHmmss-SSS.jpg` with `Locale.US`. Catbox assigns a short random remote name and extension (for example `24888d.png`).
- **Public limit:** Catbox allows anonymous uploads up to 200 MB. There is no expiry field: uploaded files stay online until they are removed through a Catbox account or by Catbox itself. Senders still enforce their own much smaller limits: native APK refuses screenshots whose encoded size exceeds **15 MiB**; screenshots above that are a hard error, not silently downscaled.
- **Availability caveat:** Catbox can reject requests with rate limiting, a size error, an error body, an HTML page, or a `5xx`. Senders must therefore never assume a 2xx status or a URL body. A `403` page, a `5xx`, or any non-URL body is handled as a normal upload failure with a clear message and a manual retry. A contract probe from the build environment uploaded a 74-byte PNG successfully (`HTTP 200`, body `https://files.catbox.moe/24888d.png`), and `GET` on that file returned `Access-Control-Allow-Origin: *`.

### 3.2 Response Validation Rule (single source of truth)

A Catbox response is **valid** only if every check below passes:

1. HTTP status is `2xx`.
2. Body is read as text with a hard cap of **2,048 bytes**; larger bodies are invalid.
3. Trim leading/trailing ASCII whitespace only (`SP`, `HT`, `LF`, `CR`).
4. No whitespace, control character, quote, angle bracket, or backslash remains anywhere in the string.
5. Total length is 1 to 200 characters.
6. The string matches this exact regular expression:

   ```
   ^https://files\.catbox\.moe/[A-Za-z0-9][A-Za-z0-9._-]{0,127}$
   ```

7. The path segment (everything after the first `/`) does **not** contain `..`.
8. Parsed as a URL: scheme is `https:`, hostname is exactly `files.catbox.moe`, port is empty (default 443), username and password are empty, query is empty, hash is empty.

Anything else — an empty body, an error body, an HTML error page, `http://`, a different host, `https://catbox.moe/` page URLs, legacy `https://litter.catbox.moe/` links, a host that merely starts with `files.catbox.moe` (for example `files.catbox.moe.example.com`), a URL with a query string, or a second line of text — is **invalid**. The sender must not publish it. The receiver applies the same host/path check to decide whether a signal is eligible for automatic download.

The expected valid shape is a single bare URL such as `https://files.catbox.moe/q29poh.png`. Catbox links do not expire on their own, and FlickPane cannot delete an upload; the file stays online until it is removed through Catbox.

---

## 4. `ntfy.sh` Signal Contract

### 4.1 Publish

- **Method and URL:** `POST https://ntfy.sh/<room>`
- **Header:** `X-Cache: no` (ntfy's documented alias is `Cache`; `X-Cache` is canonical). This stops ntfy.sh from writing the link into its 12-hour message cache.
- **Content-Type:** `text/plain; charset=utf-8`
- **Body:** the validated Catbox URL and nothing else — no JSON, no title, no trailing newline, no metadata.
- **Success:** any `2xx` response. A body in the response is ignored.

### 4.2 Subscribe

- **URL:** `https://ntfy.sh/<room>/sse?since=none`
- **Client:** native `EventSource` (no custom headers; none are required).
- **`since=none`:** explicitly asks for only messages published after the subscription opens, so stale links are not replayed when a receiver connects or reconnects.
- **Wire format (verified live against ntfy.sh):** SSE frames whose `data:` line is JSON. The first frame is an `open` event; periodic frames are `keepalive`; real signals are `message` events:

  ```
  event: open
  data: {"id":"VDKbGvn0Zmvf","time":1797766056,"event":"open","topic":"482913"}

  data: {"id":"Zcz1Vj99IAcI","time":1797766058,"event":"message","topic":"482913","message":"https://files.catbox.moe/q29poh.png"}
  ```

- **Extraction:** parse the `data` payload as JSON. Accept it only when `event === "message"` (or `event` is absent, which ntfy omits for messages in some versions) and `typeof message === "string"`. Use `id` for deduplication; fall back to the SSE `lastEventId` when `id` is absent.
- **Note on the `open` frame:** it has `"event":"open"` in the JSON but is dispatched under the SSE event name `open`, not `message`. Receivers must listen with `addEventListener("message", handler)` and must not treat `keepalive` as a signal.

### 4.3 Why a Plain URL Instead of Compact JSON

1. ntfy's REST publish body **is** the message. A plain body needs no JSON envelope or string escaping in the native sender or manual terminal commands.
2. The signal is one bearer token (the URL). There is no metadata worth carrying: the receiver derives the filename from the URL, uses ntfy's server `time` only for diagnostics, and uses its own clock for the displayed timestamp. A JSON envelope would add bytes, parsing failure modes, and a place for untrusted metadata to creep in.
3. ntfy still wraps the message in a JSON envelope on the SSE wire. The receiver unwraps that and validates the inner string with the same rules as Section 3.2.
4. **ntfy.sh rejects browser publishing** (HTTP 403 from any web page, including `file://` and `localhost`, regardless of CORS mode). The receiver therefore never publishes; its Test Simulation button is local-only. Only the Android sender (a native HTTP client, not a browser) and the `curl` / PowerShell manual commands publish.
5. **Limits:** ntfy.sh accepts messages up to 4,096 bytes; FlickPane signals are at most 512 bytes (Section 5.3). ntfy's documented default limits are about 60 requests in a burst with refill of one request per 5 seconds per visitor, 250 messages per day, and a 12-hour server cache (bypassed by `X-Cache: no`). The 512-byte and 200-character caps keep every signal far inside the message limit. Senders treat `429` as retryable and respect `Retry-After` up to 5 seconds.

---

## 5. Payload and Receiver Behaviour Contract

### 5.1 Accepted Signal Classes

Every incoming `message` string is trimmed and classified:

| Class | Rule | Receiver behaviour |
|---|---|---|
| **Trusted Catbox link** | Passes every check in Section 3.2 | Eligible for automatic download via `fetch` |
| **External link** | Valid absolute URL, scheme exactly `http:` or `https:`, no username/password, 1–512 characters, no whitespace/control characters, does not pass the Trusted rule | Listed, never fetched automatically; shows **Direct Download / Open in New Tab** |
| **Rejected** | Empty, over 512 characters, more than one line, unparsable, any other scheme (`javascript:`, `data:`, `file:`, `blob:`, `intent:`, etc.) | Listed as rejected with a short reason; no link is rendered; never fetched |

All rendering uses DOM APIs (`createElement`, `textContent`) and never interpolates incoming data into HTML. Every rendered link gets `target="_blank"` and `rel="noopener noreferrer"`.

### 5.2 Automatic Download and Fallback

1. Messages are queued and processed **one at a time** in arrival order.
2. With Auto-Download on, a Trusted link is fetched with `fetch(url, { method: "GET", mode: "cors", credentials: "omit", cache: "no-store", redirect: "error", signal })` and a **30,000 ms** timeout.
3. The response must be `ok`, have an `image/*` content type or `application/octet-stream` (a missing Content-Type header is treated as `application/octet-stream`), be non-empty, and not exceed **25 MiB**.
4. On success: `await response.blob()` → `URL.createObjectURL(blob)` → hidden `<a download="<sanitized filename>">` click → status **Saved to Downloads**. The Blob URL stays valid for **Save again** until the row is removed, the list is cleared, or the room changes, at which point it is revoked. If the filename has no image extension, `.png` is appended.
5. On **any** failure (CORS `TypeError`, network error, timeout, non-2xx such as 404 when the file was removed, redirect, wrong content type, empty or oversized file, Blob error, anchor failure): the row switches to **Manual download** with a one-line reason and a working `<a href="<url>" target="_blank" rel="noopener noreferrer">Direct Download / Open in New Tab</a>` button. The queue continues with the next item. The page never throws an uncaught error for a transfer failure.
6. With Auto-Download off, a Trusted link is listed as **Ready** with the same button.
7. External links always use the **Direct Download / Open in New Tab** button and are never fetched.
8. Browsers may prompt for or block multiple automatic downloads. FlickPane cannot detect a blocked anchor click, so every row keeps a visible button and the UI shows a short note when more than one automatic download has fired.

### 5.3 Limits and Deduplication

| Limit | Value |
|---|---|
| Maximum signal length | 512 characters after trim |
| Maximum transfer rows kept | 50 (oldest removed; its Blob URL revoked) |
| Seen message IDs remembered | 500 (FIFO eviction) |
| Automatic download size cap | 25 MiB |
| Fetch timeout | 30,000 ms |
| Seedless backlog | Never replayed (`since=none`), and repeated message IDs are ignored |

### 5.4 Connection States and Recovery

| State | Meaning | Trigger |
|---|---|---|
| `Connecting` | First attempt for the current room is in flight | Initial load or room change |
| `Listening` | SSE stream is open | `EventSource.onopen` |
| `Reconnecting` | Stream closed or errored; a retry is scheduled | `onerror`, unexpected close, browser `offline` event |

Recovery: close the broken `EventSource`, then reconnect after **3 s, 6 s, 12 s, then 30 s** for every further attempt, with ±20% jitter. Reset the delay on a successful open. The browser `online` event triggers an immediate reconnect attempt if the receiver is not already listening. A generation counter ensures callbacks from a replaced room's EventSource are ignored.

### 5.5 Filename Sanitization

Sanitization applies to every filename before it is displayed or used as a `download` value:

1. Take only the final path segment of the URL; percent-decode inside `try/catch`, then strip any path separators again.
2. Replace control characters and `< > : " / \ | ? *` with `_`.
3. Collapse runs of underscores and spaces; trim leading/trailing dots and spaces.
4. Truncate to 100 characters, preserving the extension when present.
5. If the result is empty or a Windows reserved device name (`CON`, `PRN`, `AUX`, `NUL`, `COM1`–`COM9`, `LPT1`–`LPT9`), use `screenshot-<epoch-ms>.<ext>`.
6. For Trusted Catbox links the filename already matches the strict contract; sanitization is defense in depth.

---

## 6. Timing Budget (Locked)

| Stage | Value | Rationale |
|---|---|---|
| Bubble hide → capture request (hide/settle delay) | **180 ms** | Gives the WindowManager time to remove the overlay from the composited frame so the bubble never appears in the screenshot. |
| Screenshot callback timeout | **3,000 ms** | If the service does not call back, restore the bubble and fail cleanly. |
| Bubble restore after capture | Immediately on success, failure, or timeout; target **≤ 50 ms** | The bubble is visible again before encoding and upload start. |
| Capture-in-flight lock | Whole cycle (capture → upload → signal, success or failure) | A second tap while busy is ignored; prevents duplicate uploads. |
| Double-tap debounce | **800 ms** from the last accepted tap | Swallows accidental double taps; checked in addition to the busy lock. |
| Minimum gap between capture requests | **1,000 ms** | Defense in depth; the busy lock normally enforces this. Version 1.0.0 also matched Android's Accessibility screenshot interval guard (`ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT`); 1.1.0 uses MediaProjection, which has no such guard. |
| Encode target | **≤ 3,000 ms** | JPEG quality 90 in the APK. |
| Catbox upload timeouts | connect **15 s**, write **30 s**, read **20 s**, overall call **45 s** | Screenshots are small, but mobile uplink can be slow. |
| Catbox upload attempts | **1** | No automatic retry: a timed-out upload may already have created a file, and a retry doubles it. Failure restores the idle bubble so the user can tap again. |
| ntfy signal per attempt | **8,000 ms** | Body is under 200 bytes; a slow signal is a failure. |
| ntfy signal retries | Up to **3 attempts total** on network error, `408`, `429`, `5xx`; backoff **1 s** then **2 s** (or `Retry-After` capped at 5 s) | Resilient to transient signaling blips without flooding ntfy. No retry on other `4xx`. |
| Signal failure recovery | Copy the validated Catbox URL to the Android clipboard; show that the upload succeeded but signaling failed | The image is already uploaded; the link is not lost. |
| Receiver fetch timeout | **30,000 ms** | Large screenshot over slow link. |
| Receiver reconnect delays | **3 s → 6 s → 12 s → 30 s** (cap), ±20% jitter | Recovers from sleep/network changes without hammering ntfy. |

**Worst-case Android cycle:** 0.18 s hide + 3 s capture timeout + a few seconds encode + 45 s upload + up to ~26 s signaling (3 × 8 s + 3 s backoff) ≈ 77 s before the bubble returns to idle. Typical cycle on Wi-Fi is roughly 2–5 s, dominated by Catbox.

---

## 7. Sender Flow Contract

1. Require a valid room (regex from Section 2) and, on the APK, an active screen capture session with overlay permission and a connected network. Version 1.0.0 required an enabled Accessibility service; version 1.1.0 requires a MediaProjection session approved by the user in the system dialog when Start was tapped. On failure, show a specific error and do not capture.
2. On tap: apply the 800 ms debounce and busy lock; give subtle haptic feedback; hide the bubble.
3. After 180 ms, request one screenshot. Version 1.1.0 accepts the newest frame from an `ImageReader`-backed VirtualDisplay whose timestamp is at or after the moment the bubble was hidden; version 1.0.0 called `takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, callback)` (Android 11+). If no fresh frame or callback arrives within 3 s, the capture fails cleanly.
4. Restore the bubble as soon as the screenshot result arrives (or the 3 s timeout fires). Do not keep the bubble hidden during upload.
5. Encode, enforce the 15 MiB cap, upload to Catbox with the exact multipart fields, and validate the response with Section 3.2.
6. On a valid URL, signal via ntfy exactly as in Section 4.1. On invalid upload response: no ntfy call, show "Catbox rejected the upload" (plus HTTP status where available).
7. On signal failure after retries: copy the URL to the clipboard and tell the user the link is safe to paste manually.
8. Release the busy lock and reset the bubble to idle.

---

## 8. Privacy and Security Rules

These are product requirements, not suggestions. Every surface that handles a room or a screenshot repeats the relevant warning in plain language.

1. **No FlickPane accounts or servers.** Anyone who knows a room code can subscribe to its ntfy.sh topic and publish to it; anyone who has a Catbox link can open it until the file is removed. Catbox links do not expire on their own. The room code and the upload URL are bearer secrets.
2. **Room code format is fixed at six digits (accepted risk).** Generated codes come from a CSPRNG over the full 1,000,000-code space (≈19.93 bits), leading zeros included. The receiver and APK for v1.3.0 deliberately accept this weaker namespace because the product owner asked for six-digit codes; both surfaces warn that a six-digit code can be guessed, and neither ever falls back to an empty room. A leaked or guessed room lets an intruder publish links and receive signals until **New room** rotates it. Sensitive screenshots remain out of scope.
3. **ntfy.sh is public and unencrypted at rest.** Topics are not private channels; ntfy.sh logs topic names and IP addresses for operation and abuse prevention. FlickPane sends only the Catbox URL and uses `X-Cache: no`, so the link is not stored in ntfy's cache. Do not put screenshots, filenames, device names, or any other metadata in the ntfy message.
4. **Catbox is a public file host.** Files stay online until they are removed through Catbox or by Catbox itself. There is no password, encryption, or delete button in FlickPane, and FlickPane does not send an account hash, so uploaded screenshots cannot be deleted from the app. A link shared or leaked can be opened by anyone while the file remains online. Catbox's own terms and retention apply.
5. **No end-to-end encryption.** Both relays see the screenshot in transit and Catbox stores it until the file is removed. TLS protects the hops, not the relays.
6. **Do not send sensitive content.** Screenshots can contain passwords, one-time codes, private messages, identity documents, financial data, health information, or work material. Do not use FlickPane for anything you would not upload to a public anonymous file host and a public notification topic. Follow your organization's policy.
7. **Rotate on exposure.** If the room code, desktop screen, or a Catbox link is exposed (stream, screenshot, shared screen, shoulder surfing), click **New room** on the receiver and update the sender. Rotation is instant for the receiver and stops new links from reaching the tray; the old topic and any Catbox link already published stay reachable until the file is removed.
8. **Auto-download allowlist.** The receiver auto-fetches only `https://files.catbox.moe/<file>` links that pass Section 3.2. Every other URL — even a syntactically valid `https://` link on another host — requires an explicit user click. This prevents a room intruder from using the receiver as a fetch primitive against arbitrary hosts or from dropping executable files silently.
9. **XSS and URL safety.** Only `http:` and `https:` URLs are ever shown as links. `javascript:`, `data:`, `blob:`, `file:`, `intent:`, `vbscript:`, and malformed URLs are rejected. All untrusted text is written with `textContent`. A Content Security Policy restricts network connections to `https://ntfy.sh` and `https://files.catbox.moe`.
10. **No browser dialogs.** The receiver never calls `alert()`, `confirm()`, or `prompt()`. Feedback appears inline, and destructive-looking actions such as Clear list happen immediately (only local display state is affected).
11. **Local storage only.** Room code and toggle preferences live in the browser's `localStorage`, wrapped in `try/catch`; if storage is unavailable the receiver still works for the session. No analytics, cookies, or third-party scripts.
12. **Known residual risks (accepted for v1):**
    - A room intruder who learns the code can publish links, causing bogus rows, browser download prompts, or nuisance sound alerts in the tray. The allowlist, size caps, and click-only external links contain the damage; **New room** ends it.
    - Browser privacy modes or enterprise policy can block `EventSource`, `fetch`, or automatic downloads; the UI degrades to Reconnecting or the manual button.
    - OEM battery managers can kill the Android sender; the APK provides OEM guidance and requests battery-optimization exemption.
    - Catbox can reject requests (rate limiting, size, outage); the sender reports the failure and never signals an invalid link.
    - Catbox files do not expire on their own and FlickPane cannot delete them, so every sent screenshot remains public at its link until Catbox removes it. Treat every capture as public and permanent.

---

## 9. Constants Quick Reference

```
ROOM_DIGITS            = 6
ROOM_SPACE             = 1000000
ROOM_REGEX             = ^\d{6}$
LEGACY_INPUT_PREFIX    = "flick-" (accepted only in pasted input, stripped before validation)
BUBBLE_DISMISS_ZONE_DP = 120
CATBOX_ENDPOINT        = https://catbox.moe/user/api.php
CATBOX_URL_REGEX       = ^https://files\.catbox\.moe/[A-Za-z0-9][A-Za-z0-9._-]{0,127}$  (no ".." in filename)
NTFY_PUBLISH_URL       = https://ntfy.sh/<room>
NTFY_SUBSCRIBE_URL     = https://ntfy.sh/<room>/sse?since=none
NTFY_CACHE_HEADER      = X-Cache: no
MAX_SIGNAL_CHARS       = 512
MAX_ROWS               = 50
MAX_SEEN_IDS           = 500
MAX_AUTO_DOWNLOAD      = 25 MiB
HIDE_SETTLE_MS         = 180
CAPTURE_TIMEOUT_MS     = 3000
TAP_DEBOUNCE_MS        = 800
CAPTURE_COOLDOWN_MS    = 1000
UPLOAD_CONNECT_MS      = 15000
UPLOAD_WRITE_MS        = 30000
UPLOAD_READ_MS         = 20000
UPLOAD_TOTAL_MS        = 45000
MAX_UPLOAD_BYTES       = 15 MiB
SIGNAL_ATTEMPT_MS      = 8000
SIGNAL_MAX_ATTEMPTS    = 3
SIGNAL_BACKOFF_MS      = 1000, 2000
RECEIVER_FETCH_MS      = 30000
RECEIVER_BACKOFF_MS    = 3000, 6000, 12000, 30000
```

## 10. Out of Scope for v1

- iOS sender.
- Text, clipboard, or file transfer other than screenshots.
- A FlickPane backend, accounts, or end-to-end encryption.
- Guaranteed delivery when the receiver is offline (by design, `X-Cache: no` and `since=none` mean an offline PC misses signals).
- Automatic deletion of Catbox files, expiry control, or a FlickPane delete button. Catbox keeps files until they are removed through Catbox; FlickPane uploads anonymously and cannot delete them.
- Store distribution or app-bundle publishing. The standalone APK is distributed through GitHub and installed by sideloading or ADB, which is why `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` is acceptable.
