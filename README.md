# CAPI Ecosystem — QA Engineer Take-Home Assessment

## Java Project

This repository is implemented in Java 17 using Maven, JUnit 5, Java Playwright, and JDK `HttpServer`.

```bash
mvn test
mvn exec:java -Dexec.mainClass=com.microsoft.playwright.CLI -Dexec.args="install --with-deps chromium"
java -cp target/classes com.capi.mock.MockServer
```

Complete JavaScript (Node.js + Playwright) automation suite, self-contained mock server, and QA engineering strategy covering all four parts of the assessment.

---

## Repository Structure

```text
qa-take-home-assessment/
├── package.json
├── playwright.config.js
├── mock/
│   └── mock-server.js          # Zero-dependency mock API (/sync-survey) & dynamic form (/form)
├── tests/
│   ├── api/
│   │   └── sync-survey.spec.js # Scenario A: Collision, idempotency, 429 overload, validation
│   └── web/
│       └── dynamic-form.spec.js# Scenario B: Dynamic skip logic & repeating household roster
└── README.md
```

---

## Prerequisites & Quick Start

- **Node.js:** v18+ (uses built-in `crypto.randomUUID()`)
- **npm:** v9+

```bash
# 1. Install dependencies
npm install

# 2. Install Chromium for Playwright web tests
npx playwright install chromium

# 3. Run the full test suite (starts mock-server.js automatically)
npm test
```

### Available Scripts

| Command | Description |
|---|---|
| `npm test` | Runs all API and Web Playwright tests |
| `npm run test:api` | Runs Scenario A API tests (`tests/api/sync-survey.spec.js`) |
| `npm run test:web` | Runs Scenario B Web UI tests (`tests/web/dynamic-form.spec.js`) |
| `npm run mock` | Starts the standalone mock server on `http://127.0.0.1:3000` |
| `npm run report` | Opens the interactive Playwright HTML report |

> **Note on Reference Attachments:** Place `3.Sample Survey Schema.json` into a `data/` directory if you want to drive `mock/mock-server.js` directly from a custom survey schema.

---

## Part 1: Hands-On Technical Inspection & Automation

### Scenario A: Offline Sync & Data Collision (API & Mobile)

#### 1. API Automation Approach
Implemented in `tests/api/sync-survey.spec.js` against `mock/mock-server.js`:
- **Zero-Overwrite Collision Protection:** Client-generated sequential IDs (`School_1`) are never trusted as primary keys. The server records a composite client key (`device_id::local_entity_id`) and mints a canonical server UUID (`server_id`). When Ankit and Pooja sync `School_1` simultaneously (`Promise.all`), both submissions persist intact and a `duplicate_review_flag` alerts supervisors to reconcile the real-world entity safely.
- **Idempotent Retries:** Every submission includes a client-generated `idempotency_key` (UUIDv4). If the network drops after the server saves the record but before the Android app receives the ACK, retrying with the same key returns `200 ALREADY_SYNCED` with the original `server_id`—preventing duplicate rows.
- **50,000-User 5:00 PM Burst (Thundering Herd):** Tests assert `429 Too Many Requests` with a valid `Retry-After` header under overload. On Android, WorkManager should combine **randomized jitter** (e.g., 0–15 minute window) with **exponential backoff** to flatten traffic spikes.
- **Schema Validation:** Payloads missing critical sync metadata (`device_id`, `worker_id`, `idempotency_key`, `local_entity_id`) are rejected with `400 Bad Request`.

#### 2. Testing Android Background Sync Under Poor Network Conditions
To verify resilience when connectivity drops at 99% of a photo upload:

- **Simulating 2G / Mid-Flight Drops:**
  - **Charles Proxy / Proxyman:** Configure *Throttle Settings* to a 2G profile (`50 kbps` down, `20 kbps` up, `500 ms` latency, `5–10%` packet loss). Add a **Breakpoint** on the media upload endpoint (`POST /upload-media`), allow the upload stream to nearly finish, and abort the connection.
  - **ADB / Emulator:** Cut radio mid-upload via `adb shell svc data disable && adb shell svc wifi disable`, or boot the emulator with `-netdelay gprs -netspeed gsm`.
  - **Host Network Shaper:** Use Linux `tc netem` or macOS *Network Link Conditioner* ("Very Bad Network" / "100% Loss").
- **Verification Checklist:**
  1. **Chunked / Resumable Media Uploads:** Confirm uploads use multipart/tus chunking so a 99% drop resumes from the last acknowledged chunk instead of restarting from 0%.
  2. **Decoupled JSON & Media Queues:** Lightweight JSON survey responses must sync even if a 3 MB photo upload stalls.
  3. **Atomicity & Checksum Integrity:** Server must reject truncated files; Android must not mark `media_sync_status = SYNCED` until HTTP `200/201` with a matching ETag/checksum is received.
  4. **Doze & Background Survival:** Verify sync survives screen lock, app swipe-kill, and Doze mode (`adb shell dumpsys deviceidle force-idle`).

---

### Scenario B: Dynamic Form Rendering & Regression (Web & Mobile)

#### 1. Web Automation
Implemented in `tests/web/dynamic-form.spec.js`:
- Verifies `"What is your hobby?"` stays hidden initially, appears when `"Do you have a hobby?"` is `"Yes"`, and hides **while clearing stale input** when toggled back to `"No"`.
- Verifies dynamic repeating household rosters with independent per-row nested skip logic (e.g., `Age >= 18` shows `Occupation` for Member 1 while keeping it hidden for a 10-year-old Member 2) and validates the clean serialized payload.

#### 2. Regression Strategy for JSON-Driven Dynamic Screens
Because UI screens change per survey schema, static page-object suites break easily. Focus on testing the **Contract** and the **Renderer Engine**:

1. **JSON Schema Contract Gate (CI):** Validate Survey Builder output against a strict JSON Schema (via AJV) on every PR so malformed conditions or unsupported widget types never ship to mobile.
2. **"Kitchen-Sink" Golden Master Survey:** Maintain one version-controlled schema exercising all 20+ question types, nested skip logic (`AND`/`OR`/`NOT`), cascading dropdowns, HFC rules, and multi-level repeating rosters. Run automated regression against it on both Web and Android.
3. **Fast Engine-Level Unit Tests:** Test the skip-logic evaluator, validation rules, and roster state reducer directly with truth tables before running slower UI tests.
4. **Cross-Version Compatibility Matrix:** Test the *latest* Android app against *older* cached schemas, and *older* Android app versions (common in rural deployments without auto-updates) against *new* schemas.

**Automate vs. Manual Exploratory:**
- **Automate:** Schema contract validation, skip-logic show/hide/clear-state rules, repeating roster CRUD + serialization, required-field validation, and HFC evaluation.
- **Manual Exploratory:** 100+ question end-to-end surveys, regional-language text wrapping/overflow (Hindi/Gujarati/Tamil), keyboard overlap on compact screens, deep roster back-navigation, and interruption recovery (phone calls, camera crashes, low battery).

---

### Scenario C: Offline Sync & State Management (Android WorkManager & Room)

#### 1. Extracting & Inspecting Room SQLite DB on an Unrooted Device
> **Security Note:** On a true production release APK (`android:debuggable="false"`, `android:allowBackup="false"`), Android OS sandboxing blocks `run-as` and `adb backup` on unrooted hardware.

- **On QA / Staging Debuggable Builds (Recommended):**
  1. **Android Studio Database Inspector:** Open *View -> Tool Windows -> App Inspection -> Database Inspector* to query live Room tables (`surveys`, `sync_queue`, `media_files`).
  2. **ADB Pull (Include WAL Files):** Room uses Write-Ahead Logging (WAL) by default; pulling only `.db` misses uncommitted rows. Pull all three files and open in **DB Browser for SQLite**:
     ```bash
     adb exec-out run-as com.yourapp.package cat databases/survey_app.db > survey_app.db
     adb exec-out run-as com.yourapp.package cat databases/survey_app.db-wal > survey_app.db-wal
     adb exec-out run-as com.yourapp.package cat databases/survey_app.db-shm > survey_app.db-shm
     ```
- **On Strict Release Builds (Unrooted):**
  - If `allowBackup="true"` on older Android versions: `adb backup -noapk com.yourapp.package`, then unpack with `abe.jar`.
  - Best QA practice: request a `qaRelease` / staging build variant (same ProGuard/R8 rules as prod) with an authenticated hidden QA diagnostics export or `debuggable=true` for verification.

#### 2. Forcing WorkManager Background Sync Immediately via ADB
WorkManager delegates to `JobScheduler` on Android API 23+:
```bash
# 1. Re-enable network
adb shell svc wifi enable

# 2. Locate the app's WorkManager JobId
adb shell dumpsys jobscheduler | grep -A 35 "com.yourapp.package"

# 3. Force immediate execution (bypasses backoff/idle constraints)
adb shell cmd jobscheduler run -f com.yourapp.package <JOB_ID>

# 4. Watch Worker logs live
adb logcat | grep -E "WM-WorkerWrapper|SyncWorker"
```

#### 3. Simulating HTTP 500 & Verifying Retry Without Data Loss
1. Route Android Wi-Fi through Charles Proxy / Proxyman *(requires `network_security_config.xml` trusting user CAs in QA builds)*.
2. Add a **Rewrite** rule on `POST /sync-survey` returning `500 Internal Server Error`.
3. Force WorkManager via `adb shell cmd jobscheduler run -f com.yourapp.package <JOB_ID>`.
4. **Verify:**
   - **Data Intact:** Room DB still contains the complete survey record with `sync_status = PENDING` and incremented `retry_attempt`.
   - **Safe Retry Scheduled:** `Logcat` shows `Result.retry()` (not `Result.failure()`), and `dumpsys jobscheduler` confirms the job remains queued with exponential backoff.
   - **Clean Recovery:** Disable the 500 rule, force the job again, verify `201 Created`, and confirm Room updates to `sync_status = SYNCED` with the returned `server_id`.

---

## Part 2: Complex Scenarios & Edge Cases

### Scenario D: Edge-Case Device Constraints (4GB RAM ANR After 3–4 Offline Videos)

#### 1. Reproduction & Environment Simulation
Test on a physical 4GB RAM budget handset (e.g., Redmi / Samsung A-series) or a 4GB RAM emulator:

```bash
# Simulate critically low internal storage (~150MB remaining)
adb shell df -h /data
adb shell dd if=/dev/zero of=/sdcard/storage_filler.bin bs=1M count=2000

# Trigger low-memory pressure callbacks during playback
adb shell am send-trim-memory com.yourapp.package RUNNING_CRITICAL
```

- Open 4–5 memory-heavy background apps (WhatsApp, Chrome, Maps) alongside the survey app.
- Enable *Developer Options -> StrictMode* (flags main-thread disk I/O) and *Don't keep activities*.
- Play offline training videos #1, #2, #3, and #4 sequentially while rotating the screen and locking/unlocking.

#### 2. Debugging & Proving Root Cause to Developers
Common root causes: unreleased `ExoPlayer`/`MediaCodec` hardware decoders, leaked `SurfaceView`/Bitmap references, or synchronous disk/decryption I/O on the Main Thread.

1. **Capture Memory Growth Across Videos:**
   ```bash
   adb shell dumpsys meminfo com.yourapp.package > mem_video_1.txt
   # Repeat after videos 2, 3, and 4
   ```
   A steady climb in **Total PSS**, **Native Heap**, or **Graphics / EGL mtrack** after exiting each video proves `player.release()` or decoder surfaces are leaking.
2. **Capture ANR Traces & Bugreport:**
   ```bash
   adb bugreport anr_video_bugreport.zip
   ```
   Extract `FS/data/anr/traces.txt` and inspect `"main" prio=5` to identify the exact call blocking the UI thread for more than 5 seconds.
3. **Heap & System Profiling:** Capture `.hprof` heap dumps after Video 1 vs. Video 3 in Android Studio Memory Profiler (or attach LeakCanary logs) and record a **Perfetto** trace showing `kswapd` thrashing or GC pauses.
4. **Bug Report Package:** Include device specs + free RAM/storage, screen recording, `dumpsys meminfo` delta table across videos 1–4, main-thread ANR stack trace, and `.hprof`/Perfetto artifacts.

---

### Scenario E: HFC (High-Frequency Checks) Engine Test Plan

| ID & Type | Scenario & Input | Expected Behavior |
|---|---|---|
| **HFC-01 (Positive)** | `Age = 12` AND `Education = "College"` | Triggers `reask_and_flag`; highlights conflicting fields and prompts verification. |
| **HFC-02 (Positive)** | `Sleep Well = "Yes"` AND `Sleep Hours = 4` | Triggers `reask_and_flag`; asks worker to verify sleep quality or hours. |
| **HFC-03 (Negative / Boundary)** | `Age = 15` AND `Education = "College"` | Condition is strictly less than 15; does **not** trigger HFC. |
| **HFC-04 (Negative / Boundary)** | `Sleep Well = "Yes"` AND `Sleep Hours = 6` | Condition is strictly less than 6; does **not** trigger HFC. |
| **HFC-05 (Correction)** | Trigger HFC-01, then change `Education` to `"Primary"` | Re-evaluates immediately; warning clears and no false flag is stored. |
| **HFC-06 (Infinite Loop Prevention)** | Genuine outlier (`Age = 14`, `"College"`): worker re-confirms same value | After max re-ask count (1–2 prompts), unlocks **"Confirm & Override with Reason"**; sets `hfc_flag = true` with reason and lets worker proceed without trapping them. |
| **HFC-07 (Null / Skipped)** | `Age = 12`, `Education` hidden by skip logic (`null`/`""`) | Safely skips evaluation without null-pointer crash or false flag. |
| **HFC-08 (Multi-Rule Collision)** | One answer violates 2 HFC rules simultaneously | Groups/prioritizes warnings cleanly without stacked blocking dialogs. |
| **HFC-09 (Back-Edit Bypass)** | Pass HFC, navigate back 3 screens, change `Age` from `20` to `10` | Re-evaluates cross-question HFC rules before final submit; prevents silent bypass. |
| **HFC-10 (Offline Persistence)** | Trigger HFC override offline, force-kill app, reopen, and sync | `hfc_flags` + override reason persist in Room DB and sync intact to the backend audit log. |

---

## Part 3: QA Process & AI Integration

### 1. First 30 Days as the First Dedicated QA Engineer
- **Days 1–7 (Baseline & Risk Audit):** Review Crashlytics/ANR logs and field-ops tickets to map top failure modes (data loss, sync hangs, crashes). Separate `Dev` -> `Staging` -> `Production` environments and set up a realistic **Device Matrix** anchored on a 4GB budget Android handset.
- **Days 8–14 (Lightweight Quality Gates):** Define lean **Entry Criteria** (PR reviewed, unit tests green, deployed to Staging, clear AC) and **Exit Criteria** (0 P0/P1 bugs, offline sync + golden survey smoke green). Introduce 15-minute pre-dev "Three Amigos" reviews on high-risk stories and standardize bug reports (repro steps, device, Logcat/network trace).
- **Days 15–21 (High-ROI CI Automation):** Integrate Playwright API + Web Builder smoke suites and JSON schema contract checks into GitHub Actions (target runtime under 5 minutes per PR). Establish the "Kitchen-Sink" Golden Survey for mobile regression.
- **Days 22–30 (Safe Release Pipeline & Metrics):** Replace direct-to-prod pushes with Play Console tracks (**Internal** -> **Closed Beta with 5–10 pilot workers** -> **Staged Rollout 10% -> 50% -> 100%**). Track escaped production bugs, ANR rate, and regression cycle time.

### 2. Leveraging AI in Day-to-Day QA
- **Daily Use Cases:** Generating boundary/negative test matrices from PRDs, synthesizing localized test datasets, summarizing verbose Android `ANR traces` and Logcat dumps, and accelerating Playwright test scaffolding.
- **Concrete Example (Scenario B — Dynamic Schemas):**
  1. Provide `Sample Survey Schema.json` to an LLM to parse all `visibility_condition`, `validation`, and `roster` nodes.
  2. Auto-generate a **combinatorial truth table** covering every skip-logic branch, unreachable dead-end questions, circular dependencies, and stale-value leaks on toggle.
  3. Scaffold data-driven Playwright `test.each()` specs directly from the truth table, then manually verify selectors and assertions to keep CI deterministic.

### 3. Automation ROI & Tooling Justification
- **Automate:** Deterministic, high-impact paths—`/sync-survey` collision & idempotency contracts, JSON schema validation, skip-logic/HFC math, and core Survey Builder CRUD.
- **Keep Manual:** Rapidly evolving UI prototypes, outdoor readability/ergonomics, low-literacy comprehension, and flaky OS-level hardware interrupts.
- **Why JavaScript + Playwright:**
  - **Single Stack for a Solo QA:** One language and runner (`@playwright/test`) covers both API (`request`) and Web UI (`page`) testing.
  - **Native Concurrency:** `Promise.all` cleanly reproduces simultaneous multi-device sync collisions.
  - **Auto-Waiting:** Eliminates brittle `sleep()` calls when testing dynamic DOM mutations from skip logic and repeating rosters.

---

## Part 4: UI/UX & User-Centric QA

### Evaluating the "Training Video Hub" Beyond Functional Pass/Fail
For low-literacy rural field workers on budget 4GB Android phones outdoors, functional correctness ("video plays, button routes") is only the floor. Field-readiness requires testing **cognitive load, sunlight legibility, one-handed ergonomics, font scaling, and offline affordances**.

### 6 Specific UX/UI Issues to Flag
1. **Wall of Text (3 Paragraphs) for Low-Literacy Users:** Dense prose causes fatigue and abandonment. Recommend concise icon-backed bullet points paired with an optional **local-language audio voiceover (TTS/MP3)** toggle.
2. **Below-the-Fold "Next" Button:** On compact 360x640dp screens, users often fail to recognize a page scrolls and assume the screen is stuck. Pin the primary CTA to a **sticky bottom bar** with a clear directional icon.
3. **Undersized Touch Targets:** Standard buttons frequently fall below the **48x48dp** minimum target size, causing mis-taps during one-handed outdoor use.
4. **Sunlight Glare & Low Contrast:** Budget LCD screens (~300–400 nits) wash out subtle grays and translucent video controls outdoors. Require **WCAG AAA contrast (7:1+)** and bold, opaque Play/Pause/Replay-10s controls.
5. **System Font Scaling & Viewport Overflow:** Many users bump Android font size to `1.3x–2.0x`. Three paragraphs plus an embedded player risk clipped labels, overlapping text, or broken video aspect ratios.
6. **Missing Offline & Progress Indicators:** Without a clear "Available Offline" badge, video duration, or completion indicator, workers hesitate over mobile data charges or skip mandatory training early.

### Systematic Testing Approach
- **Automated Layout & Accessibility Audit:** Run Google **Accessibility Scanner** to catch contrast and touch-target failures; re-test at maximum Android *Font Size* and *Display Size*.
- **Field Environment Checks:** Test outdoors in direct sunlight at 60% brightness, test in *Grayscale* mode to ensure meaning never relies solely on color, and verify one-handed thumb reach on a budget handset.
- **Zero-Text "Blur Test":** Blur/hide the 3 paragraphs and verify a first-time user can still play the video and advance purely through icons and visual hierarchy.

### Constructively Communicating Non-Functional Bugs to Design & Dev
- **Tie to Field Outcomes, Not Personal Taste:** Frame around measurable impact (*"Workers on 360dp screens won't see the Next button without scrolling, risking training drop-off"*) rather than subjective critique.
- **Tag & Triage Cleanly:** Log under a `UX / Field-Usability` label with agreed severity so critical usability blockers are prioritized alongside crashes.
- **Pair Evidence with Low-Effort Fixes:** Attach a 10-second budget-phone screen recording or outdoor photo plus a pragmatic suggestion (e.g., *"Sticky 52dp bottom CTA + collapsible text with audio icon"*).
- **Shift Left:** Mirror Figma designs onto a physical 360dp phone *before* implementation to eliminate rework.