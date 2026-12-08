# CLAUDE.md - WakeOnNoti

Android app (Kotlin, Jetpack Compose, no other libraries): watches notifications,
fires rules (alarm / webhook). Public repo `NiklasVelo/WakeOnNoti`.
Owner: Niklas. Sibling projects in `D:\Dev`: UmAi (whose hub/update flow this
updater copies), AutoAI (gets notifications through a rule's webhook to its server's
`/api/notify`; it has its own phone app now, see "AutoAI left in 0.3.0" below).

**Naming AutoAI here:** call it "AutoAI" and describe it as an AI advisor app that is
still in closed beta (no open access yet). Never use the name of the owner's own agent
instance: AutoAI lets every user name their agent, so the universal name is AutoAI.

## Release workflow - the repo must always carry the newest APK

After any change that should reach the phone:

```powershell
git commit ...; git push                           # on main; publish.ps1 refuses anything else
powershell -File scripts\publish.ps1 -Bump patch -Notes "what changed"
```

Only a clean, tested state is released. Before it writes `VERSION` and builds the APK it runs
`git fetch --tags origin` (release tags are made on GitHub by `gh release create`, so a
clone does not have the newest ones by itself) and stops unless: branch `main`, clean tree,
`main` == `origin/main`, version not tagged, `:app:testDebugUnitTest` green,
`:app:lintDebug` without errors. Right before the upload it checks branch, tree and
`origin/main` once more. `-DryRun` stops after the checks (no APK, `VERSION` untouched),
`-NoPush` after the build. `-SkipTestsAndLint` is for emergencies only; the git checks cannot
be skipped.

**Every release needs a note** (plain text, shown on GitHub and in the app's update panel): `-Notes`,
or else `CHANGELOG.md`'s *Unreleased* section, or `publish.ps1` stops. Keep `CHANGELOG.md` up to date: a
change a user notices gets a line under *Unreleased*, and the release commit files it under the version.

Then it bumps `VERSION`, builds + verifies the signed APK, commits
`release/WakeOnNoti.apk`, creates GitHub release `vX.Y.Z`, then writes and pushes
`release/version.json` LAST - that file is the update channel installed apps poll
(`BuildConfig.UPDATE_MANIFEST_URL`, raw.githubusercontent.com, ~5 min CDN cache that
ignores query strings - a fresh release can take that long to be offered).

Why GitHub and not UmAi's hub (`hub.example.com` stands for its address): the hub only
answers clients holding the UmAi friend token, and anything baked into this public APK is
public; the hub is also hard-wired to UmAi's file names and android channel. The client
parses the same manifest shape (version/file/sha256/size/notes, plus `url`), so moving
to a public hub channel later is a one-line change of UPDATE_MANIFEST_URL.

**Signing key**: `%APPDATA%\Secrets\WakeOnNoti\.env` + `wakeonnoti-release.jks`
(never in the repo). Losing it means no installed copy can ever update in place
again - users would have to uninstall and lose their rules. Never publish a
debug-signed build; the script checks the certificate (`CN=WakeOnNoti`).

## Releases from the release server (prepared, AutoAI task #1741)

The owner's plan: every app is built, signed and published by AutoAI's own release server
(`release.gartronis.de`), not the PC. Prepared here, **not switched on**: `scripts/publish.ps1` stays the way until the
first release from that server. What the build offers for it:

- `-PunsignedRelease=true`: the release APK comes out unsigned (`app-release-unsigned.apk`); the release server signs
  it afterwards with **the same keystore** (copied there once by the owner; certificate SHA-256
  `6a3e6bab92b92cc874dd676167f02f9228d9825498ceb8bcf218a4e83277e757`, the one of 0.3.0 to 0.4.1). A new key would
  strand every install; a key rotation (v3) does not help below Android 9, and minSdk is 26.
- `-Pwakeonnoti.updateManifestUrl=https://...json`: where the app looks for updates (default GitHub's
  `release/version.json`, as before). The release server's recipe sets its own manifest. The updater reads that
  manifest unchanged: `file` lies next to it, the other fields (`format`, `app`, `sig`, `kid`, `cert_sha256`, ...) are
  ignored (`UpdaterTest`).
- **The bridge**: the first release the server makes (0.4.2) asks the release server. Then ONE commit of
  `release/version.json` on GitHub names 0.4.2 with `url`/`urls` = the release server's file and its sha256/size, so
  every install up to 0.4.1 takes it from there and asks the release server from then on. Nothing else on GitHub is
  needed after that.
- The release server needs an IPv6 address: the GitHub raw host is first in `urls` precisely because github.com has
  none (see Hard-won details).
- Not yet: checking the manifest's own signature (`autoai-release-v2`) in the app; it needs the release server's
  public key for this app, which does not exist yet.

Built and tested on Linux (AutoAI's server, JDK 17, Android SDK 37.1): `:app:testDebugUnitTest --rerun :app:lintDebug`
616 tests green, and `:app:assembleRelease -PunsignedRelease=true` builds.

## Play Store release (planned, decided 2026-10-29)

Goal: an install without the Play Protect block (see Hard-won details) and the easiest
install for everyone; the GitHub APK stays. What it will take - verify each against
the policy current at the time, these are from memory:

- Play Console developer account (one-time fee, identity verification). New personal
  accounts must run a closed test with a minimum number of testers for ~14 days first.
- A `play` product flavor **without the self-updater, REQUEST_INSTALL_PACKAGES and UPDATE_PACKAGES_WITHOUT_USER_ACTION**:
  Play forbids apps updating themselves outside Play. The `github` flavor keeps it.
- **Play App Signing with the existing release key** (upload it; do not let Google
  generate one). Then GitHub and Play builds are the same signer and a GitHub install
  can switch to Play in place, keeping its rules. A Google-generated key would force
  uninstall + export/import.
- Console declarations: foreground service types (mediaPlayback, specialUse - may
  need replacing), USE_FULL_SCREEN_INTENT (allowed for alarm apps, must be declared),
  the battery-optimization request intent, and whether notification-listener use needs
  a declaration.
- Privacy policy URL and the Data safety form: notification content is processed on
  the device; it leaves only through rules the user configures (webhook). No server of
  our own and no account are involved any more.
- targetSdk must meet Play's current minimum at submission time (36 for new apps and updates since 2026-08-31;
  the app has it since #1414).

## Layout (`app/src/main/java/io/github/niklasvelo/wakeonnoti/`)

- `data/` - `Model.kt` (Rule, RuleAction, Settings, JSON via org.json),
  `Store.kt` (filesDir/config.json, AtomicFile, single writer thread), `ConfigKeeper.kt` (reads and
  writes it, the last good copy and what happens when it cannot be read or is from a newer version; no
  Android, unit-tested),
  `AutoAiLeftovers.kt` (what 0.2.9 and older left behind, no Android in it, unit-tested),
  `Credentials.kt` (a webhook's passwords and tokens: the http:// warning, masking for logs, the markers
  in config.json and exports; no Android, unit-tested),
  `EventLog.kt` (filesDir/log.json, newest first, 200 entries), `LogWrites.kt` (when log.json is written:
  in batches; no Android, unit-tested), `LogMerge.kt` (where an entry goes: a notification that stays is
  one entry; no Android, unit-tested), `Stamps.kt` (the times every
  notification moves, written at most once a minute; no Android, unit-tested), `Moment.kt` (a moment by
  the wall clock, the clock since boot and the boot number, how long ago it was, and the same moment on
  today's clocks; no Android, unit-tested).
- `engine/` - `NotiEvent` (flattens a notification to title/text, plus its people and call signals;
  `ringing` decides whether a call is the caller calling, `callDetails()` is the call's log text),
  `Matcher` (`whyNot` says why a rule does not fit, for the log),
  `PatternGuard` (a rule's regex with a length and time limit, off the main thread; no Android,
  unit-tested), `ContactMatch` (the rule's contacts
  and typed numbers/prefixes: link, number, prefix, name; no Android, unit-tested), `CallTracker` (once
  per call, ringing -> answered; no Android, unit-tested), `Dedupe` (is it news: key + content, the
  30 s window across keys; no Android), `CatchUp` (what came while the listener was disconnected: the
  stamp, the 30-minute limit, what fired, the cooldowns, kept in the prefs; no Android, unit-tested),
  `RuleVerdict` (whether a rule fires, and why not; the cooldown; no Android, unit-tested),
  `RuleEngine` (dispatch, the catch-up on a reconnect, stops an alarm when its call is answered, logs a
  call's details and every rule's verdict).
- `system/` - `NotiListener` (the NotificationListenerService; `isLive()` is the real
  binding check), `ListenerDoctor` (self-check every 2 min + on resume/boot/job, repair
  ladder, outage notification, the status the UI shows), `RepairBackoff` (the doctor's pause between
  automatic repairs; no Android, unit-tested), `Health` (permission checks,
  fix intents, `rebind()`/`nudge()`), `RebindNudge` (dummy component the nudge flips),
  `Watchdog` (15-min job, the one-shot check job after a disconnect, boot receiver, optional
  keep-alive FGS), `KeepAliveStart` (whether that FGS runs, why not, and its status line; no
  Android, unit-tested), `CheckHold` (holds a job or a broadcast until the doctor's check is over, with a
  time limit; no Android, unit-tested), `Notifications`, `DndCheck` (what Do Not Disturb does to an
  alarm, for the status list; only copied-in Android constants, unit-tested),
  `AutoAiCleanup` (removes what 0.2.9 and older left on the phone, once), `Apps` (an app's name and
  icon, the apps the picker lists).
- `alarm/` - `AlarmService` (mediaPlayback FGS, alarm stream, vibration,
  auto-stop), `AlarmStart` (an alarm's start: Android refusing the FGS, the wake lock's length;
  no Android, unit-tested), `AlarmActivity` (full-screen over lock screen), `Sound.kt` (`AlarmSound`:
  the looping player on the alarm stream and its gain; `StreamOverride`: that stream at max and back;
  `SoundPreview`: the editor's preview).
- `actions/` - `Http`, `Webhook` (fills a rule's webhook into a `PendingCall`), `StrictJson` (whether a
  body template is JSON; no Android, unit-tested. Not org.json: it reads unquoted words and ignores
  what follows the first value), `Outbox` (the queue's rules: `PendingCall`, `Wait`, `Attempt`, `Delivery`
  with backoff, verdict per status, Retry-After, limits, log texts; no Android, unit-tested),
  `WebhookQueue` (the file, the sending thread, the timer, `WebhookJob`, the network callback).
- `update/Updater.kt` - check, download, PackageInstaller session, what Android answers. `ApkDownload` (the release's
  APK: https and the manifest's sha256 or nothing; no Android, unit-tested), `InstallWatch`
  (the install handed to Android until its result: the prompt, the 10-minute limit, whose result it is; no Android,
  unit-tested).
- `ui/` - plain screen stack in `MainActivity` (no nav library). `ContactChips` opens the system
  contact picker.

## Versions

AutoAI task #1414 (2026-12-05), after the build had stood still since 0.1 (AGP 8.6.1, Gradle 8.9, Kotlin 2.0.20).

| | before | now |
|---|---|---|
| Gradle | 8.9 | 9.8.2 |
| Android Gradle plugin | 8.6.1 | 9.4.1 |
| Kotlin, and its Compose compiler plugin | 2.0.20 | 2.5.0 |
| Compose BOM | 2024.12.01 | 2026.12.00 |
| compose ui / material3 / material-icons-core | 1.7.6 / 1.3.1 / 1.7.6 | 1.13.1 / 1.5.0 / 1.7.8 |
| activity-compose / core-ktx | 1.9.3 / 1.13.1 | 1.13.0 / 1.19.1 |
| compileSdk | 35 | 37.1 |
| minSdk, JDK, junit, org.json (tests) | 26, 17, 4.13.2, 20240303 | the same |

- **Gradle, AGP and Kotlin move together,** by the support table of the Kotlin Gradle plugin
  (kotlinlang.org, "Configure a Gradle project"), not each to its newest. Kotlin 2.5.0 names Gradle 8.14-9.8.1 and AGP
  8.8.2-9.4.1; of those lines the last patch was taken (Gradle 9.8.2). Gradle 9.9.3 and AGP 9.5.3 were out, without
  a Kotlin that names them; lint's `AndroidGradlePluginVersion` warning about Gradle 9.9.3 is that, and stays.
  AutoAI-App went the same way in its task #1013 (`docs/build-tools.md` there), one Kotlin earlier.
- **AGP 9 compiles Kotlin itself:** no `org.jetbrains.kotlin.android` plugin and no `kotlinOptions` any more,
  `jvmTarget` follows `targetCompatibility`. The compiler's version is the `buildscript` classpath line of the root
  `build.gradle`; it has to be the compose plugin's version too.
- **The unit tests' compile classpath has `android.jar` first since AGP 9,** and so Android's org.json stubs, while
  the tests run against the `testImplementation` org.json. `AutoAiLeftoversTest`'s `keySet()` did not compile. The
  `KotlinCompile` block of `app/build.gradle` puts the real one back in front; no test is changed to fit the stubs.
- **There is no `testReleaseUnitTest` since AGP 9**, so no `releaseUnitTestRuntimeClasspath` to lock either.
- **compileSdk 37.1** is what Compose 1.13 asks for in its AAR metadata; it only says which APIs the code may name.
  What a phone does goes by targetSdk: "targetSdk" below. The SDK Platform 37.1 was already on the PC (AutoAI-App).
- **What else changed in the APK:** the libraries brought navigationevent, window, savedstate-compose, graphics-shapes
  and kotlinx-serialization-core along (release classpath 81 -> 103 modules, the build's own 146 -> 113). The release
  manifest gained two optional `uses-library` lines of `androidx.window` and nothing else: no permission, no component.
  The release APK grew from 1.32 to 1.54 MB.
- **New warnings, not errors:** lint's `UseKtx` (15, `SharedPreferences.edit`/`String.toUri`), new with AGP 9's lint;
  Kotlin 2.5's unused-return-value check on the `runCatching { }` that swallow on purpose; material3's deprecated
  `Slider` overload (`RuleEditor`). `bundleOf`, deprecated in core-ktx 1.19, was replaced (`AlarmInfo.toBundle`).

## Buttons and chips

material3 1.5.0 (with the Compose BOM of #1414) draws an outlined button's text grey and its outline pale, unselected
filter, assist and input chips with that pale outline, a segmented button's unselected parts transparent (they were
`surface`: on the webhook's card the method row looked different) and buttons that are off in other greys. The old look
is kept, as in AutoAI-App (Niklas there, inbox #2188; AutoAI carried that over to this app, Niklas did not decide it
for WakeOnNoti), in a commit of its own that can be dropped alone.

- **`ui/ButtonLook.kt` is the one place** that draws `Button`, `OutlinedButton`, `TextButton`, `FilterChip`,
  `AssistChip`, `InputChip` and `SegmentedButton`: wrappers under material3's names with 1.3.1's values by colour role.
  In package `ui` a plain call is the wrapper; another package imports it from `io.github.niklasvelo.wakeonnoti.ui`.
  **Never import the library's** (`ButtonLookSourceTest` fails; an IDE offers it). A parameter a call needs and a
  wrapper lacks goes in there.
- **A colour of its own** (`colors = ButtonDefaults.textButtonColors(contentColor = error)`, the alarm's Stop) leaves
  that button the library's grey while it is off: neither ever is.
- Another outlined kind (`SuggestionChip`, `OutlinedIconButton`, `ElevatedButton`...) gets the new look too: wrap it
  there before its first use.
- **Compared pixel by pixel** (2026-12-05, `umai_test`, light theme, the same config and the same taps and swipes):
  the build before the update, the update without the wrappers and with them; home, the rule editor in five
  stretches (app and contact chips, both segmented rows, the alarm and webhook cards with a "Send test" that is off),
  settings in three, the log with its filter chips. With the wrappers nothing differs but what changes by itself
  (clock, "Listening since", log entries, one "Last repair" line) and text smoothing of 1-2 levels of 255. Without
  them the chips, the webhook's method row, the log's filter chips and the settings' outlined buttons differ.
  **The same swipe scrolls about 9 px less with Compose 1.13** than with 1.7: compare scrolled screens aligned.
  Not compared: the dark theme, and a phone's own wallpaper colours.

## targetSdk 36

AutoAI task #1414 (2026-12-05): Google Play takes new apps and updates only with targetSdk 36 since 2026-08-31 (35
keeps an app that is already there available). What 36 switches on, on Android 16 and later only (on Android 15 the
app behaves as with 35), and what it means here, read from Android's "Behavior changes: Apps targeting Android 16":

- **No opting out of edge-to-edge** (`windowOptOutEdgeToEdgeEnforcement` is ignored). Never used: `MainActivity`
  calls `enableEdgeToEdge()` and every screen is a `Scaffold` with its insets; `AlarmActivity` pads its content by
  `systemBarsPadding()`. Android 15 already enforced edge-to-edge for 35.
- **Predictive back:** `onBackPressed` is no longer called and `KEYCODE_BACK` not dispatched. Neither is used: back
  goes through Compose's `BackHandler` (`MainActivity`'s screen stack, `RuleEditor`), which is the supported way.
  At the home screen no handler is on, so the system animates back to the launcher.
- **Orientation and resizability are ignored on large screens** (smallest width >= 600 dp). Nothing is fixed in
  the manifest.
- **`elegantTextHeight` is ignored, `scheduleAtFixedRate` runs a missed period only once:** neither is used.
- Opt-in only, not taken: strict intent matching (`intentMatchingFlags`), the local network permission.
- For all apps on Android 16, whatever their target (so the 0.4.x on a phone with 16 already lives with them):
  JobScheduler's runtime quota also for jobs started in the foreground or beside a foreground service (the
  watchdog's and the webhook queue's jobs are short), the hardening against intent redirection (the updater starts
  the installer's own intent from `EXTRA_INTENT`, which the system made), broadcast priorities only within a process.
- **Coming with 37** (not asked by Play yet): the local network permission becomes enforced. A webhook to a LAN
  address (Home Assistant, a NAS, AutoAI's local test server) will then need it.
- **Verified on the emulator** (2026-12-05, debug build of the branch unless said; a throwaway Android 16 AVD from
  `system-images;android-36;google_apis;x86_64`, a Pixel 6 profile with gesture navigation, and `umai_test` on 15):
  - Android 16: edge-to-edge right on home, editor (also with the keyboard up: the field stays above it), settings
    and the alarm screen. Back by gesture and by `KEYCODE_BACK` from settings, the rule editor and the log went
    home; at home it went to the launcher with the process alive. A PIN lock, screen off, a "wakeup" post: the
    alarm screen over the lock (`mKeyguardOccluded=true`), screen on, `AlarmService` foreground with type
    mediaPlayback (0x2), Stop ended it and the lock was back. Keep-alive foreground with specialUse.
  - The webhook queue on 16: 503, retried after 5 s, 200, "Got through on attempt 2". After a 503 with the
    listener cut off and the process killed (`run-as kill -9`), keep-alive off: `WebhookJob` started the process
    and delivered after 8-17 s, three times; the 0.4.1 build (targetSdk 35) did the same in 8 s twice. **Once**
    (the first such run, right after `am force-stop` and a new config.json) JobScheduler held the job for more than
    4 minutes with `Ready: true` and every constraint met, and the watchdog's check job too; the update to the
    other build started the process (MY_PACKAGE_REPLACED) and it went out then. Not seen again, with either target.
  - The R8 release build (debug key, targetSdk 36) on 16: example rule saved, its alarm rang (heads-up while the
    app was in front, the alarm screen from it), Stop; no crash, no missing class.
  - Android 15 (`umai_test`): keep-alive foreground, the alarm screen with the screen off, the queue's 503 -> 200.
  - Not tried: a real phone (One UI), the self-update's install prompt on 16 (the intent-redirection hardening),
    large screens on 16, Android 14 and older.

## Dependency locks

Gradle's dependency locking (AutoAI's task #1227): every version the build resolves to stands in a lockfile that is
committed, and a build that resolves to another one stops. AutoAI's vulnerability watch reads them to tell what the APK
holds from what only the tests and the build use.

- `app/gradle.lockfile`: `releaseRuntimeClasspath` (what the APK is built from) and the unit test classpath
  `debugUnitTestRuntimeClasspath` (`app/build.gradle`; AGP 9 has unit tests for the debug build only). `buildscript-gradle.lockfile`: the build's own classpath, the plugins and what they bring (root
  `build.gradle`).
- **After a new, updated or removed library or plugin**, write them again and read the diff:
  `.\gradlew :app:dependencies --write-locks` (it writes both files).
- A stale lock stops `gradlew testDebugUnitTest` already, as the test classpath holds the app's libraries too.
- **A version taken back is not taken back by `build.gradle` alone:** the lock holds the higher version, and a build that
  asks for a lower one is satisfied by it. Write the lock again.
- **A configuration that is not named in `app/build.gradle` is not locked** (a `debugImplementation` or a
  `releaseImplementation` of its own would need its classpath there).
- **A configuration that goes away keeps its lines:** `--write-locks` rewrites only what it resolves. After AGP 9
  took `releaseUnitTestRuntimeClasspath` away, its old versions stayed in the file; delete both lockfiles, then write.
- **The wrapper** checks Gradle's own ZIP (`distributionSha256Sum`). A new Gradle goes in with
  `.\gradlew wrapper --gradle-version <v> --gradle-distribution-sha256-sum <sum from gradle.org/release-checksums>`,
  run twice, so that the new version writes the JAR and the scripts too.
- Switched on on 2026-12-01 with no change of what is built: the same modules in the same versions on all four
  classpaths before and after (81 release, 84 for each unit test run, 146 of the build), and a release APK (debug key,
  from `clean`) whose 70 entries were byte for byte those of the one built just before. Since #1414: 103 release,
  106 unit tests, 113 of the build; the release APK has 85 entries.

## Testing

Unit tests: `gradlew testDebugUnitTest` (`app/src/test`, plain JVM). JUnit 4 and org.json
are test-only dependencies; org.json is needed because the JVM sees only Android's stubs of it.
Logic worth a test goes into a class without Android in it, like `AutoAiLeftovers`.
A made-up token in a test is put together from parts (`"123456789:" + "AAHk..."`): this repo has
GitHub's push protection on, which takes a Slack, Discord or Telegram token written in one piece
for a real one and rejects the push, for every commit in it.

**CI** (`.github/workflows/ci.yml`, AutoAI task #1417): every push and pull request runs
`./gradlew testDebugUnitTest lintDebug` on GitHub's `ubuntu-latest` with Temurin 17, without
signing key or secrets. A failed run keeps the test and lint reports as its artifact
`test-and-lint-reports`. It runs on Linux, so a test must not count on Windows; `gradlew` stays
executable in git (mode 100755). The actions are pinned to a commit: an update puts in the new
commit and its tag in the comment. `setup-gradle` keeps `cache-provider: basic`, as its default
cache is proprietary and under Gradle's terms of use.

**Android 16:** the SDK has `system-images;android-36;google_apis;x86_64` since #1414. A throwaway phone AVD:
`avdmanager create avd -n <name> -k "system-images;android-36;google_apis;x86_64" -d pixel_6` (answer `no`), started
like `umai_test`, deleted with `avdmanager delete avd -n <name>` afterwards.

Emulator `umai_test` (API 35, a Pixel Tablet profile: 2560x1600, landscape, smallest width 800 dp) boots headless:
`D:\Android\sdk\emulator\emulator -avd umai_test -no-window -no-audio`.
Grant access with `adb shell cmd notification allow_listener <pkg>/io.github.niklasvelo.wakeonnoti.system.NotiListener`,
fake notifications with `adb shell cmd notification post -t Title tag "'text with spaces'"`
(the inner quotes matter: adb's remote shell splits arguments again). After `adb root` it posts
nothing (`NameNotFoundException: root` in logcat): `adb unroot` first. `umai_test`'s quick-boot snapshot can come up
with adbd as root already (`adb shell id`).
The debug build is `io.github.niklasvelo.wakeonnoti.debug` and debuggable, so a test
config can be pushed with `run-as <pkg> sh -c 'cat > files/config.json'`.
Debug builds also carry `DebugHooks` (src/debug, never in release): `adb shell am broadcast
-a drop_listener -n <pkg>/io.github.niklasvelo.wakeonnoti.system.DebugHooks` unbinds the
listener, `-a nudge` runs the nudge alone. Watch `dumpsys notification` ("Live notification
listeners", "Snoozed notification listeners") and logcat `ListenerDoctor` /
`NotificationManagerService$NotificationListeners`. `-a alarm_slow_start` starts a test alarm and
holds the main thread 8 s before the service gets it: `appops set <pkg> START_FOREGROUND deny`
meanwhile makes Android refuse `startForeground` after it let `startForegroundService` through.
Set before a rule fires, the same app op refuses `startForegroundService` itself;
`appops set <pkg> USE_FULL_SCREEN_INTENT deny` takes the full-screen intent away (`default` gives it back).

`cmd notification post` has no flag for ongoing, and the listener ignores this app's own
notifications, so an ongoing one needs another app: a few lines calling `setOngoing(true)`, or
`startForeground` for a service. An AVD runs only once: to test beside a session that holds
`umai_test`, create a second AVD.

**The webhook to AutoAI's server without the real one:** run AutoAI's `server/autoai_server.py`
locally (`scripts/phone_e2e/server.ps1` there sets test tokens and a temp folder), and give a rule
a webhook to `http://10.0.2.2:18485/api/notify` with the header `X-AutoAI-Token: e2e-notify-token`
(the emulator reaches the PC's 127.0.0.1 as `10.0.2.2`). The server answers 503 until the target
device has polled once. Nothing touches the live instance, its memory or the real server. The editor
warns about that token going over http:// - rightly, and only a warning.

**The webhook queue:** a few lines of Python's `http.server` on the PC that answer from a list
(503, 429 with Retry-After, then 200) and log what came, reached as `http://10.0.2.2:<port>`. The
queue is `run-as <pkg> cat no_backup/webhook_queue.json`, the job `dumpsys jobscheduler | grep -A40
"u0a<uid>/2: "` (constraints, latency), the attempts logcat `WebhookQueue`. To end the process with
the job left in place: `cmd notification disallow_listener ...` (or nothing binds it again at once),
then `run-as <pkg> kill -9 <pid>`. **Not `am force-stop`**: it cancels the app's jobs as well.
Offline: `svc wifi disable` and `svc data disable`.

## Hard-won details

- **The listener can start the alarm FGS from the background even with battery
  optimization on** (Android 15 logged `PROC_STATE_BFGS`, `BFSL`): the system
  binds a notification listener like a foreground service. The fallback
  notification (`CH_FALLBACK`, FLAG_INSISTENT + full-screen intent) is for the
  devices where that does not hold.
- **Android can also refuse at `startForeground`, after `startForegroundService` went through
  (AutoAI task #1415).** Up to 0.4.1 only `startForegroundService` was guarded; a refusal in
  `onStartCommand` (ForegroundServiceStartNotAllowedException from 12 on, on 15 also a mediaPlayback
  FGS started from BOOT_COMPLETED; a SecurityException for an app op or, from 14 on, the type's
  permission) ended the process, the listener with it. Now `AlarmStart` catches it: nothing ringing ->
  the fallback notification, a log entry with the exception, `stopSelf(startId)`; an alarm ringing
  already goes on. Read in AOSP 15 `ActiveServices.setServiceForegroundInnerLocked`: all of these are
  thrown after `r.fgRequired = false`, so the stop does not bring `bringDownServiceLocked`'s "did not
  then call startForeground" crash; only programming errors (null notification, a type not in the
  manifest) come before it. The fallback gets its full-screen intent only where
  `canUseFullScreenIntent()` (14+); AlarmActivity's Stop closes it when nothing rings (opened from the
  fallback and refused again). Vibration failing is logged, not thrown.
  **The wake lock** lasts the rule's auto-stop + 1 min (`AlarmStart.wakeLockMs`), 12 h at most and for
  "ring until stopped" (it was a fixed hour); a second trigger renews it with its own minutes. It is
  not reference-counted, or each renewal would add a count and the one release in `stopAlarm` would
  leave it held. Verified on the emulator (2026-12-05, API 35, debug build, a second
  AVD): a 1-minute rule took the lock and its auto-stop released it after 61 s; an unlimited alarm
  re-triggered by that rule stopped 61 s later with one release; `alarm_slow_start` + the app op made
  `startForeground` throw ("Foreground not allowed as per app op", after "Background started FGS:
  Allowed ... PROC_STATE_BFGS"): same pid afterwards, no crash past the 10 s FGS timeout, service gone,
  no wake lock, listener still live, fallback shown with full-screen intent; the app op set before a
  rule fired: fallback without full-screen intent once USE_FULL_SCREEN_INTENT was denied; opened, the
  activity showed "Alarm", Stop closed it and the fallback; Stop on an unlimited alarm released the lock.
- **The keep-alive service can fail to start in silence (AutoAI task #1422).** Up to 0.4.1 a refused
  `startForegroundService` was a logcat line and a refused `startForeground` ended the process. Now
  `KeepAliveStart` catches both, and what throws nothing: `startForeground` that returns without
  effect, and a start that never comes (30 s). **So "did not throw" is not "runs"**: the status line
  asks Android (`getRunningServices`, which still lists an app's own services, `foreground` among
  them). The line shows only while the setting is on; a failed start is logged once per kind and
  process until it runs again. No automatic retry: the next process start or Start in the line.
  A service that Android takes out of the foreground later shows in the line only, not in the log.
  Seen on the emulator (2026-12-05, API 35, debug build):
  - app op `START_FOREGROUND deny`: SecurityException from `startForegroundService`. Denied only
    after that call (a temporary sleep behind it): from `startForeground`; the service stopped itself,
    same pid 50 s later, nothing in the crash log. `ignore`: neither call threw, nothing in the
    foreground.
  - battery use restricted (`RUN_ANY_IN_BACKGROUND ignore`): a running service lost the foreground;
    a sticky restart got ForegroundServiceStartNotAllowedException and then a silently ignored
    `startForeground`. Start with the app in front worked while still restricted. After lifting it,
    a fresh start could still end up outside the foreground without any error, until Start.
  - a sticky restart keeps the service in the foreground over the process's death, so both calls can
    be refused for a service that runs. At App.onCreate it was not listed as foreground yet, a moment
    later in `onStartCommand` it was: the log then gets "did not start" and "is running now".
- **Dedupe must not use the notification's `when`.** `cmd notification post`
  (and many apps) refresh it on every in-place update, so an identical re-post
  rang again. Identity is key + title + text (+ newest message time for chats);
  `onNotificationRemoved` forgets the key so a re-alert after dismissal fires - once 30 s have
  passed. The same words (of the same app) are news at most once in 30 s, under any key. The window
  runs from the post that was news; dismissals and held-back posts do not move it. Swiped away and
  back sooner (under the old key or a new one), or text A to B and back to A: quiet for the rest of
  the window, then its first post is news. There is no timer, Android has to hand it over again,
  which may be hours later. Up to 0.4.1 it stayed quiet in every later unchanged update (Niklas,
  AutoAI task #1430: swiped away and back at once stays quiet, but only for the 30 s). A copy under
  another key of a notification that still shows stays quiet for good, and so does what a
  (re)connect seeds. Calls are not affected. `DedupeTest` pins it.
- **Play Protect hard-blocks browser/file-manager installs of this app** ("kann Zugriff
  auf sensible Daten anfordern ... Identitätsdiebstahl und Finanzbetrug", 2026-10-29).
  That is *enhanced fraud protection*: permission-based (notification listener, SMS,
  accessibility) + install-source-based, NOT signing-key reputation - UmAi passes only
  because it declares none of those. Signing with UmAi's key would not help. Ways in:
  `adb install`, or Play Protect scanning off for the install. README "Installing".
- **github.com has no IPv6 address** (nor do its release-asset hosts); raw.githubusercontent.com
  does. On the owner's phone (IPv6-only mobile data) the update check worked and the
  download failed with "Unable to resolve host github.com". Downloads therefore come from a
  commit-pinned raw URL first, with the release asset as fallback (`urls` in version.json).
  AutoAI's server (`server.example.com` stands for its address) has no AAAA record either -
  a webhook to it can fail on that network the same way until the VPS gets one.
- **The update's "Installing" could hang for good (AutoAI task #1411).** Android sends
  STATUS_PENDING_USER_ACTION with `setPendingIntentBackgroundActivityLaunchAllowed(false)` (AOSP 15
  `PackageInstallerSession.sendOnUserActionRequired`), so `InstallReceiver` can put the prompt up only
  while the app is on screen (Android 10+). Left during the download, the prompt never appeared, no
  result came, and the state stayed "Installing" (no button, no more checks) until the process died -
  with a bound listener, days. Now `InstallWatch` follows the session: a prompt asked for while away goes
  up when MainActivity resumes (plus the "is available" notification, whose tap opens the app); no
  result 10 minutes after the commit or the prompt last going up -> session abandoned, update offered
  again (Available); a session Android no longer has (`getSessionInfo` null) -> offered again when the
  app opens. Its own abandon reports "aborted" (`dispatchSessionFinished`), so results go by session
  id and those are ignored. Leftover sessions (Android keeps them 3 days, 50 per app) are abandoned
  before a new install. **Android 12+ updates without the prompt**: `setRequireUserAction(
  USER_ACTION_NOT_REQUIRED)` + UPDATE_PACKAGES_WITHOUT_USER_ACTION (normal permission). Read in AOSP
  `computeUserActionRequirement`: a self-update (`targetPackageUid == mInstallerUid`) qualifies whoever
  installed the app, unless another installer owns its updates (Play's update ownership, 14+); also
  needed: install from unknown sources allowed, a target SDK the platform accepts (Android 15: 33+),
  not the same package again within 30 s (`SilentUpdatePolicy`). Any of these failing just brings the
  prompt back. The permission is granted with the install, so the first update *to* the version that
  declares it still asks. Silently, the app is killed and replaced: `BootReceiver`'s "updated"
  notification is the way back. **A prompt left with Home stays in the installer's task** after its
  session is abandoned; the next session's prompt with NEW_TASK alone only brought that task to the
  front (START_TASK_TO_FRONT, `result code=2` in logcat's `ActivityTaskManager: START`), so the new
  session got no prompt and "Cancel" went to the old one. A session's first prompt therefore also
  sets CLEAR_TASK (`InstallWatch.Show`).
  Verified on the emulator (2026-12-05, API 35, a throwaway AVD beside the others, debug builds
  with `UPDATE_MANIFEST_URL` pointed at a throttled local server, a prompt build without
  `setRequireUserAction` and a 90 s limit): Home during the download -> no start attempt, the "is
  available" notification, opening the app put the prompt up; Home on the prompt -> the panel's
  button brought it back; 90 s later the session was abandoned (its "aborted" ignored) and the
  update offered again with a log entry; then a new attempt with the old prompt still in the
  background showed a fresh prompt (`flg=0x10008000`, result 0) and Update installed it; Cancel ->
  "Update cancelled" + Retry. The real build (0.4.1 with the permission, installed by adb) updated
  itself to 0.4.2 without any prompt: no CONFIRM_INSTALL start, the app closed, "updated"
  notification. Not seen: a real phone (One UI), the GONE case (a session vanishing without a
  result), and the first update from 0.4.1 or older, which has to ask.
- **No update without https and a matching sha256 (AutoAI task #1419).** Up to 0.4.1 a manifest
  without `sha256` installed whatever came, from any address. `ApkDownload` now refuses both before
  loading anything, never loads an address that is not https (other mirrors are still tried) and
  deletes a download whose checksum differs; the user reads "Update failed: ..." and the log gets it.
  The update is still *offered* then, so that a broken manifest shows up. `publish.ps1` writes both
  (`sha256` of `release/WakeOnNoti.apk`, https `urls`): a hand-edited `version.json` has to keep
  them, as would another channel (UmAi's hub). **For updater tests on the emulator:** the manifest
  may still come from a local http server, the APK may not - take an https address for it, or relax
  `isHttps` in a throwaway build. Unit-tested only, not yet run on a device.
- **Alarm volume = stream at max + player gain.** STREAM_ALARM has only ~7 steps, so a
  rule's own volume raises the stream to max (`StreamOverride`, restored on stop) and
  sets the precise level with `MediaPlayer.setVolume` (`AlarmSound.gain`: 0.3 dB per %,
  1 % ≈ -30 dB). Verified in `dumpsys media.audio_flinger`: 40 % plays at -18 dB.
  A real alarm stops any editor preview first, or the two restores would fight.
- **Do Not Disturb: the channel's bypass does not make the alarm audible (AutoAI task #1416).**
  AlarmService plays and vibrates itself, as `USAGE_ALARM`, and Android mutes that by app-ops in two
  cases only, `setBypassDnd` or not: total silence, and "priority only" with *Alarms* switched off.
  The bypass only keeps the notification (the full-screen Stop screen) from being held back.
  **Notification access includes Do Not Disturb access** (NotificationManagerService's
  `checkPolicyAccess` counts enabled listeners), so `isNotificationPolicyAccessGranted()` is false only
  without notification access, and the app does not declare `ACCESS_NOTIFICATION_POLICY` (the system's
  access list does not even show it): the status entry sends to notification access then. A channel
  created without the access has no bypass, and the first start creates them before access is given:
  `onListenerConnected` creates them again. The status (`DndCheck`) therefore asks whether alarms get
  through, now (`consolidatedNotificationPolicy`, Android 11+) and as the user's settings are
  (`notificationPolicy`). A schedule or mode with its own policy shows only while it is on.
  Verified on the emulator (2026-12-05, API 35, debug build, `cmd notification set_dnd`, `dumpsys
  audio` / `vibrator_manager`): with the bypass set, "priority" and "alarms" played; "none", and
  "priority" with Alarms off, gave `mutedState:appOps` and `ignored_app_ops`. Fresh install: bypass
  false before access and, up to 0.4.1, still false after granting it until the next process start;
  now true at once. The status row showed each state, also switched from the quick settings.
- **A lost listener is not repaired by `requestRebind()`** (owner's Galaxy A17, 2026-11-03:
  no notifications, Repair did nothing, the rest of the app still worked). Read in AOSP
  `ManagedServices`: `setComponentState` returns early unless the component is snoozed,
  so requestRebind only undoes our own requestUnbind; after "binding died" the system
  retries once (10 s) and then stops (`mServicesRebinding`); `registerServiceLocked` skips
  anything it still believes bound. What works: static `requestUnbind(cn)` +
  `requestRebind(cn)` (API 34+) - snooze, cut, bind fresh - and, for "no binding at all",
  any PACKAGE_CHANGED of our package (`onPackagesChanged` -> `rebindServices`).
  **Never toggle the listener component itself**: `trimApprovedListsForInvalidServices`
  checks `getServiceInfo` without MATCH_DISABLED_COMPONENTS, so a change processed while
  it is disabled deletes notification access. Hence `RebindNudge`. Verified on the
  emulator; the One UI state itself is not reproducible there (stock Android restarted
  every crash and force-stop by itself).
- **A repair needs a job or a broadcast that is still open (AutoAI task #1407).** With its listener
  gone the process holds nothing: it falls to cached (procState 19), and the freezer freezes it 10 s
  later (`freeze_debounce_timeout`), so a check posted on the doctor's thread for later does not run.
  Up to 0.4.1 the watchdog job reported done after 32 ms with its repair still running, the boot
  receiver returned before its check 15 s later, and a disconnect's own check at +15 s never ran
  (emulator: listener dropped in the background, process frozen at ~15 s, still dropped a minute
  later). Now `CheckHold` holds the job (limit 2 min) and the BOOT_COMPLETED / MY_PACKAGE_REPLACED
  broadcast (`goAsync`, limit 45 s) until `ListenerDoctor.checkThen` calls back. Both broadcasts are
  background ones, ANR after 60 s (foreground: 10 s); read in AOSP `ActivityManagerService`,
  `UserController`, pm `BroadcastHelper`. The receiver ends as soon as the listener is live, else
  after the 15 s grace and the repair. A disconnect also schedules a one-shot job
  (`Watchdog.checkLater`, id 3, >= 15 s), which wakes a frozen process. Scheduling an id whose job
  runs stops that job, hence the `getPendingJob` check. Android 8-13 hand BOOT_COMPLETED to one app's
  receiver after the other: there a hold delays the apps after ours, only when the listener is not
  bound within 15 s. Verified on the emulator (2026-12-05, API 35, debug build): job 1 forced right
  after a drop held 1.5 s through the repair; the check job repaired a frozen process ~28 s after a
  drop; an update with a snoozed listener held MY_PACKAGE_REPLACED 16.5 s (procState 11, not frozen)
  through the repair; a real reboot found the listener bound, boot check done after 14 ms. A
  broadcast sent from a root shell made `dumpsys notification` list the listener as live while NMS
  had not bound it: trust NMS's own log lines and the app's.
- **`hasAccess()` must ask NotificationManager** (`isNotificationListenerAccessGranted`),
  not Settings.Secure: the setting lags, and right after access was granted the doctor saw
  a connected listener with "no access" and posted a false outage notification.
- **Switched off access is posted once per loss (AutoAI task #1410, `OutageNotice`).** Up to 0.4.1
  only the process remembered it, so every new one (boot, watchdog job, opening the app) alerted
  again, also someone who had switched access off on purpose. Now `accessLossReported` in the prefs
  holds until any check finds access on, connected or not; it is set only if the app may post
  notifications. It also takes back an "access is off" that an earlier process posted. A listener
  gone with access on is still posted once per outage and process.
- **"Pause app activity if unused" never applies while notification access is on.**
  `isAutoRevokeWhitelisted()` (and `PackageManagerCompat.getUnusedAppRestrictionsStatus`,
  which is that call on 11+) only sees the user's or installer's exemption; PermissionController's
  `HibernationPolicy` also exempts any app with an *enabled* notification listener
  (`ExemptServicesLiveData`), and Settings then greys the switch out (One UI hides it). The old
  check stayed red on the owner's A17 with nothing to switch (2026-11-03). Verified on the
  emulator: access on -> switch disabled+off; access off -> switch enabled+on.
- **Durations go by the clock since boot, not the wall clock (AutoAI tasks #1431, #1434, #1437).** A clock
  set back held cooldowns and `Dedupe`'s 30 s until it had caught up, and so it did the catch-up stamp, the
  doctor's repair backoff (its 10 s wait held the doctor's thread), the updater's 6-hour background
  check and the webhook queue's pauses and 24 hours. `NotiEvent.elapsed` (SystemClock.elapsedRealtime;
  `postedAt` for what a reconnect finds) is what both are measured by, `NotiEvent.time` stays the wall
  clock for what is shown, sent and compared with post times. `elapsed` differs with every post:
  whatever is keyed on a whole `NotiEvent` has to leave it out (`CatchUp.judgedAs`), and a test that
  copies an event with a new `time` has to give it a new `elapsed`.
  - **What has to last a while is a `Moment`** [time, elapsed, boot number] (`Store.now()`), and
    `Moment.ageAt` says how long ago it was: within its boot by the clock since boot, after a reboot by
    the wall clock but never by less than the uptime, so with the clock set back it is over that long
    after the boot at the latest. Without a boot count (-1) a reboot shows only while the phone has been
    up for less than back then. Kept so: a rule's last firing (`CatchUp`, JSON), the catch-up stamp (three
    longs in the prefs, `listenerLiveUntil`/`listenerLiveElapsed`/`listenerLiveBoot`, which `Stamps`
    writes together), the last update check (`updateChecked`, JSON), the webhook queue's times (its file,
    see "Webhooks go through a queue"). The doctor's `RepairBackoff` is one in memory only: a new process,
    so every reboot, repairs at once.
  - **Old forms:** 0.4.1's `updateCheckedAt` (wall clock) counts as from before this boot
    (`Moment.byWallClock`), so a phone up 6 hours checks once right after the update to this version; the
    next check removes it. A stamp by the wall clock alone (builds after 0.4.1 only) counts as it did,
    once, and not at all if it is ahead of the clock.
  - **The stamp is compared with post times**, which are by the wall clock as it read at the post.
    `CatchUp.since` puts it on today's clock by the clock since boot where that is more than a minute
    before the wall reading (the clock was set back since), else keeps the wall reading (small
    corrections; a clock set forward, so what came before the change still counts as new); after a
    reboot at most the boot. A post time does not say which reading it was taken by: what was posted
    in the span the clock was set back by, before the stamp, looks newer; `plan` takes it as known only
    if it is more than a minute ahead of the clock. Dedupe and `handled` keep the rest from ringing
    twice - not one that a cooldown held back, after a process death (judged by its post time again).
  - Still on the wall clock: `KeepAliveStart`'s "refused at", for display only.
  - **The cooldown had hidden a second problem:** after a clock set back every notification still
    showing looked newer than the stamp, so a reconnect replayed them; with the cooldown running on, an
    old one rang (emulator). `CatchUp.plan` now takes a post time more than a minute ahead of the clock
    as known. To set the emulator's clock: `settings put global auto_time 0`, `adb root`,
    `date -u MMDDhhmmYYYY.ss`, `adb unroot`.
  - Verified on the emulator (2026-12-05, API 35, debug build, the clock set back by a day): cooldown
    and the 30 s ran out on time, the cooldown also across a killed process; an update and a restart
    replayed nothing old, a dropped listener still caught up. Across a reboot: unit tests only.
  - #1434 verified on the emulator (2026-12-05, API 35, debug build, `umai_test` with `-read-only`, which
    keeps its changes across `adb reboot` until the emulator ends). Listener cut off by
    `disallow_listener`, clock set back a day, a "wake" post, `allow_listener`: it fired, "came while the
    listener was disconnected"; the same with the process killed (`run-as kill -9`) and the clock set
    back another day, where the earlier one, still showing a day "ahead", did not ring again. Clock set a
    day ahead, stamp written, listener cut off, `adb reboot` (the clock comes back right, boot count
    16 -> 17), a post, access back: all three posted since the boot went through the rules, the "wake"
    one fired. Opening the app replaced `updateCheckedAt` with `updateChecked` [time, elapsed, 17].
    Unit tests only: the repair backoff (repairs do not fail on the emulator) and the background check
    itself (debug builds skip it). Read the app's log a few seconds after the event: it is written 3 s
    after its first new entry, notification entries alone up to a minute later (#1432).
- **A title part is a repeat only as whole words of a longer one** (`NotiEvent.join`, task #1431): by
  letters alone the sender "Anna" vanished in the group "Annabell's party". The text is joined alike.
- **Group summaries are skipped** - they repeat their children.
- **A rule's regex must not run on the main thread unguarded (AutoAI task #1421).** The rules are
  checked in the listener's callbacks, and a pattern like `(a+)+$` on a long run of "a" and a "b" can
  backtrack practically forever there. `PatternGuard` gives a pattern the first 8000 characters and
  1 s on a thread of its own; given up is no match and an ERROR in the log. Never use
  `containsMatchIn` on a user's pattern directly. **A CharSequence that throws after a deadline would
  not work**: Android's `Matcher` calls `input.toString()` on reset and copies that into ICU's memory,
  so `charAt()` is never called while matching (read in AOSP android15-release, libcore
  `Matcher.java` and `external/icu` `libcore_bridge`); the JVM of the tests does call it. Android's
  bridge sets no ICU time limit and nothing interrupts a running match, so a given-up thread goes on
  (lowest priority) until the match or the process ends: hence at most two per pattern, then it is
  skipped. The matching natives are plain JNI (no `@FastNative`), so such a thread should not hold up
  the GC. The JVM shortcuts some runaway patterns that ICU may not (`(a+)+$` is only quadratic there;
  `(.*a){30}$` never ends on it). `.*foo.*bar` on 8000 characters took 0.65 s on the PC's JVM: do not
  tighten the limits without measuring. Unit-tested only, not run on a device.
- **What came during a listener outage is caught up on the reconnect (AutoAI task #1402).** Up to
  0.4.1 everything showing at `onListenerConnected` was seeded as known, so a wake-up that came while
  the listener was gone never rang. `CatchUp` keeps the time it was last surely connected
  (`listenerLiveUntil` in the prefs): moved by every posted or removed callback (so whatever was
  handed over live was posted before it), the doctor's connected check, a disconnect and the end of
  a catch-up; held from the first line of `onListenerConnected` until the catch-up is done, as the
  doctor sees the new connection live at once. A showing notification with a later `sbn.postTime`
  goes through the rules with that post time as `NotiEvent.time` (cooldown, the 30 s dedupe, the
  webhook's `{time}`), if at most 30 minutes old (Niklas, 2026-12-05); an older one fires nothing,
  webhooks included, and logs an ERROR naming the rules it would have fired. No stamp yet (the
  first start after the update) catches up nothing. Nothing twice: `Dedupe` while the process lives;
  after a process death the hashes of what fired or was given up (`handledRecently`: key + content,
  forgotten on a removal seen live, so a re-alert after a dismissal still fires) and the rules' last
  firings (`rulesFiredAt`: cooldowns now hold across a restart).
  Verified on the emulator (2026-12-05, API 35, debug build, a keyword rule with an alarm): listener
  dropped (`drop_listener`) with the process alive, and the process killed (`run-as <pkg> kill -9`,
  the system restarted it within 2 s): what was posted in the gap fired once on the reconnect, an
  unchanged re-post of one that had fired did not. Too old: `drop_listener`, kill, post, clock 31
  min ahead (`settings put global auto_time 0`, `adb root`, `date -u MMDDhhmmYYYY.ss`, `adb unroot`),
  then open the app: nothing fired, one ERROR. An update (`install -r`) caught up nothing.
- **The two stamps are written at most once a minute (AutoAI task #1420).** Before, every posted
  notification wrote `lastNotificationAt` and `listenerLiveUntil`, every removal the latter, and each
  write rewrites the whole prefs file - every second with a music player. `Stamps` holds both and
  writes them together once one is 60 s ahead of what is stored; a disconnect and a finished
  reconnect write at once. The running process reads the held values; after a kill (an update too)
  they are up to a minute behind, never ahead. Anything that reads one after a restart has to bear
  that: the catch-up compares post times with it without any slack. So besides what fired, what a
  rule fits and was held back as no news (or as "fired for this call already") goes into
  `handledRecently` (`CatchUp.heldBack`). Only the next process reads those entries: the running one
  has the exact stamp, and `Dedupe` may still let a waiting one through (#1430). A cooldown needs no
  entry, it is judged by the post time again - so new words every second under a cooldown write
  nothing. `heldBack` does not match re-posts again: it reuses what the rules said of the news
  (`CatchUp.judged`), as each pattern run costs a thread, and a given-up one run twice on the same
  text would use up both of `PatternGuard`'s slots. Accepted: after a kill, what was seen live in that last minute, still shows and has no
  entry counts as "came while disconnected" in the log; with an outage over 30 min a cooldown-held
  one would be logged as missed; a rule added or changed in that minute can fire for it.
  Unit-tested (`StampsTest`, `CatchUpTest`), not run on a device.
- **log.json is written in batches (AutoAI task #1432).** Each write rewrites the whole file (200
  entries) through `AtomicFile`. Up to 0.4.1 every entry brought one within 3 s, so with "Log incoming
  notifications" on (the default), a music player that changes its notification every few seconds had
  it written every 3 s. Now `LogWrites` decides:
  - An entry that only says a notification came: within 3 s if the last write was a minute ago or
    more, else a minute after that write, with whatever came meanwhile. A stream of them is one write
    a minute; a single one goes out as quickly as before.
  - Any other entry (fired, error, info): within 3 s, and it takes the waiting ones along.
  - `EventLog.flush`: at once. The log screen reads the memory, so it always shows every entry.
  - **Flushed** where the process may end without another word: `NotiListener.onListenerDisconnected`
    and `onDestroy`; `App.onTrimMemory` (the app leaving the screen is UI_HIDDEN); a crash (the default
    uncaught exception handler waits up to 1 s for the write, then hands on to Android's); the updater
    before it commits an install (waits up to 2 s: an update without a prompt kills the process).
    Notification entries come only through the bound listener, and the process holds no other
    component; without the listener it is cached and frozen 10 s later. **UI_HIDDEN comes only once the
    process falls to "important background" or below:** with the listener bound (procState 5), Home
    brings none (`pendingUiClean=true` in `dumpsys activity processes`); it comes at once when the listener
    unbinds after the app was on screen. `am send-trim-memory` refuses a process with a bound listener
    ("foreground process").
  - **Accepted:** a process killed outright while the listener is bound (force stop, `adb install`, the
    system short of memory: no callback) loses the notification entries of up to the last minute, the
    other kinds up to 3 s, as before.
  - The timer waits by System.nanoTime, the executor's own clock, which stops in deep sleep: a waiting
    entry may wait for the phone to wake up. It is in memory meanwhile.
  - A write takes every entry added before it starts; one added while it runs gets a write of its own.
  - Verified on the emulator (2026-12-05, API 35, debug build, `umai_test` with `-read-only`, log.json's
    mtime and inode read every second): 50 posts with new words under one key, one every 3 s for 144 s,
    made 3 writes, 60 s apart (before: one every 3 s), and all 50 were in the file; a single post a
    minute after the last write was in it within 5 s; a waiting entry was in it at once after
    `disallow_listener` and after `am crash` (the restarted process then logged it again as caught up,
    #1420's accepted case). Not on a device: the updater's flush, an entry of another kind bringing the
    write forward (unit-tested).
- **A notification that stays is one entry in the log (AutoAI task #1438).** The log keeps 200 entries.
  With "Log incoming notifications" on, a music player whose notification gets new words with every
  track (or navigation, a download: every few seconds) added an entry each time and pushed everything
  else out within minutes, the rules that fired and the problems included; #1432 only wrote it less
  often. Now the updates of a notification that stays are one entry (`LogMerge`): the next takes its
  place at the top with its newest title and text, `count` one more and the `first` it had; the log
  screen shows "updated N times since ...". Which ones: `NotiEvent.logKey`, ongoing or a foreground
  service's (a playing music player's is the latter and need not be ongoing, see "Ongoing" below), never
  a call or a missed call.
  - **Why merging and not a share of the 200 for each kind:** a share would keep the rules that fired
    and the problems, but the player would still push out every other notification, and a notification's
    entry is how one tells that Android delivered it (README, "If alarms don't fire"). Merging takes the
    cause away and leaves the log as it was otherwise: one list, 200 entries, the same file size. The
    cost: the earlier words of such a notification are not in the log; a rule that fired on them has an
    entry of its own with them.
  - **Why not any notification updated quickly:** a chat's or a mail app's notification updated under
    one key is a new message each time, and its entry is what shows it came; a time window would also
    have to go by the clock since boot (see "Durations go by the clock since boot"). Not covered so: a
    notification that does not stay but changes every few seconds, and many notifications under
    different keys. They push the rest out as before.
  - Calls keep an entry per post: ringing and answered come under one key, and each entry says what it
    carried and what each rule made of it.
  - log.json holds `key`, `count` and `first` for such entries only. An older version reads the file and
    leaves them out; an entry from before reads as one of its own. After a restart the next update goes on
    in the entry it had. A notification dismissed and posted again under its key goes on in it too.
  - It goes when it is the oldest of the 200, like any other; the next update starts a new one.
  - When log.json is written (#1432) is unchanged: a merged update counts as a notification entry.
  - Unit-tested (`LogMergeTest`), not run on a device. That a foreground service's notification reaches
    the listener with FLAG_FOREGROUND_SERVICE, ongoing or not, was seen on the emulator (2026-11-05, the
    "Ongoing" detail below).
- **Compose text needs a Surface.** AlarmActivity drew a bare Column with a
  background, and all text came out black on black (LocalContentColor default).
- **No BOM in JSON or .env.** Windows PowerShell 5.1 `Set-Content -Encoding utf8`
  writes one; org.json then rejects version.json. publish.ps1 writes with
  `UTF8Encoding($false)`.
- **Android backup carries only config.json** (`res/xml/data_extraction_rules.xml` for 12+,
  `backup_rules.xml` for 6-11, both as one `<include>`; `BackupRulesTest` keeps them so).
  shared_prefs/state.xml is this phone's own: `listenerHadAccess`, restored onto a new phone
  without access, would make the doctor report a lost access the phone never had. The log stays
  too. Android filters by the *installed* app's rules on restore as well, so even a backup made
  by an older version restores only config.json. Verified on the emulator (2026-11-03, `bmgr`
  with LocalTransport, `adb root` to read
  `/data/user/0/com.android.localtransport/files/1/_full/<pkg>`; device transfer with
  `settings put secure backup_local_transport_parameters is_device_transfer=true`). Copies outside
  Android's backup (root backup apps, maybe OEM transfer tools) are not covered.
- **An unreadable config.json** (`ConfigKeeper`) used to start an app without rules and without a
  word; `config.broken.json` is the damaged file itself and nothing to restore from. Now
  `config.lastgood.json` follows every load and save that worked. The trap: after a loss the app
  holds an empty config, and the next save (a toggled switch) becomes the last good state. So at a
  loss the last good state is copied to `config.restore.json`, which only Restore or Discard remove
  (import does not); a second loss merges into it by rule id. Discard also saves, or the next start
  would find the same damaged file and offer the same state again. If the copy cannot be written
  (storage full), it is held in memory and `lastgood` is not touched until it is written. A missing
  config.json counts as a loss if `lastgood` has rules. The log gets the exception's class and the
  size, never its message: org.json quotes the whole file there, webhook tokens included. None of
  these copies is in Android's backup. Verified on the emulator (2026-12-05, API 35, debug build:
  cut-off and zero-byte file, start without an activity, notification tap, Restore, Discard).
- **A config.json from a newer version is left alone (AutoAI task #1423).** Up to 0.4.1 `format`
  was written and never read: a newer file was read, what was unknown dropped, and the next save
  wrote it back cut down. Now `Config.isNewer` (none = 1; anything that is not a number up to
  `Config.FORMAT` is newer) is asked before the rules are read, so a file this version cannot read at
  all stays too.
  - **Raise `Config.FORMAT` with anything an older version would drop or misread** (a field, an action
    type, an enum value): the check sees nothing else. `RuleJsonTest` pins what format 1 holds.
    `contacts` and `skipOngoing` came without a new format; 0.4.1 and older check nothing anyway.
  - `ConfigKeeper.fromNewer` then writes nothing: not config.json, not the vault (it would drop the
    tokens only the unknown parts name), not the last good state; `save` answers false. `replace` is
    the one way over it and only the user asks for it (*Stay on this version*, import, restore): the
    file's bytes go to `config.newer.json` first, no copy, no write. Nothing reads that copy.
  - An export is then the file as it is (null if a token is written out in it). Importing a newer
    file elsewhere is allowed, after the dialog says what is left out.
  - No passing through of unknown fields instead: the JSON mapping is by hand, unknown action types
    and enum values would still go, and `Credentials` would not see tokens in unknown places.
  - Not checked: the format of the copies (lastgood, restore), of `secrets.json` and of the webhook
    queue.
  - Verified on the emulator (2026-12-05, API 35, debug build, a throwaway AVD): a format-2
    config.json showed both cards and stayed byte for byte over a toggled rule; its export was the
    same bytes; *Stay on this version* and an import each left the copy and a format-1 file. The
    first dialog text put `takeIf` behind only half a joined string and read "so rules null" for
    every ordinary import; hence `importQuestion`, which is unit-tested.
- **AutoAI left in 0.3.0, and what 0.2.9 and older left behind goes at the first start.**
  Forwarding, AutoAI's inbox and its board moved to AutoAI's own phone app, in a private repo; their
  hard-won details are in its CLAUDE.md and in AutoAI's docs. Why the token had a vault
  (`TokenVault`, Keystore) is in this file as of 0.2.9, in the history. What reaches AutoAI now is an
  ordinary rule with a webhook to `/api/notify`. Its notify token sits in the rule's header and
  opens nothing else, so it is no leftover; `AutoAiLeftovers` matches the action type `autoai`
  exactly, never anything that merely reads "AutoAI".
  - config.json: `ConfigKeeper.load` saves at once what it read, without the fields. They would otherwise
    stay in the file until the next save. No marker: the file itself says, so a start after a
    failed write repeats it, and an old backup restored later is cleaned as well. It only ever
    saves after a read that worked: saving an empty config over rules that failed to load would
    be the one way this could lose them.
  - Everything else: `AutoAiCleanup`, until all of it worked (marker `leftoversRemoved` in the
    prefs): caches, the vault in `no_backup/` and the Keystore key `autoai_token`, the prefs, the
    channel. Deleting the channel also takes any inbox notification off the screen. It must never
    keep the app from starting, so no step throws.
  - `config.broken.json` can hold a plain token, so the token is cut out of it as text; the rules
    in it stay. A config.json that does not parse keeps its bytes until the next save, as it always
    did. Only a plain token in such a file stays until then.
  - A rule that loses its only action stays, with no action, and the log says which (kind ERROR,
    so it shows as a problem). Importing an old file logs the same.
  - Out of reach: exports the user keeps, and earlier Google backups until Android replaces them.
    Only changing the token on the server invalidates those.
  Verified on the emulator (2026-11-06, API 35, a real 0.2.9 with vault, inbox, board and a
  showing inbox notification, updated in place without opening the app; AutoAI's real server 0.2.1;
  then the signed 0.2.9 from `release/` to a signed 0.3.0, so through R8 too).
  Read the Keystore as root: `sqlite3 /data/misc/keystore/persistent.sqlite "select alias from
  keyentry"`. A deleted channel stays in `dumpsys notification` with `mDeleted=true`.
- **"Ongoing" and "shown by a foreground service" are two things.** On API 35 a foreground
  service that does not call `setOngoing(true)` has `NO_CLEAR|FOREGROUND_SERVICE` and no
  `ONGOING_EVENT`, so `sbn.isOngoing` is false and it would fire on every track change. That is
  what the rule option "Skip ongoing notifications" is for, so `Matcher` checks both
  (`NotiEvent.ongoing`, `foregroundService`).
  Verified on the emulator (2026-11-05, a catch-all webhook rule, a small test app): with the
  option, ongoing posts, their in-place updates and both kinds of service were received and did
  not fire, also after a restart; a normal post did, and so did an ongoing one that turned normal
  with new text. Without the option all of them fired.
- **Contacts in rules (0.4.0) need no contacts permission.** `ACTION_PICK` on `Phone.CONTENT_URI`
  grants a read of the one data row picked (display_name, display_name_alt, lookup, number); the rule
  keeps that copy (`RuleContact`), so a renamed contact keeps its old name until picked again. The
  plain contact list (`Contacts.CONTENT_URI`, no number) is only the fallback. Old files without
  `contacts` load as "from anyone"; versions before 0.4.0 ignore the field and fire such a rule for
  everyone. Matching (`ContactMatch`): a `content://com.android.contacts/contacts/lookup/<key>` person
  (lookup keys compared by their "."-joined parts, ".." is a dot inside a part), a `tel:` person or a
  number in the title (same last >= 7 digits, only a trunk 0 or the same country code before them),
  or the name (or the reversed name) in the title as whole words. Never the text: in a group chat it
  is other people's words. For chats only the newest sender counts, not `EXTRA_PEOPLE_LIST` (everyone
  in it).
  What Google's Phone app gives (emulator API 35, 2026-11-30, real calls via `adb emu gsm call|accept|cancel
  <number>`): CallStyle with `android.callType` 1 (incoming) that turns into 2 (ongoing, text "Ongoing
  call") **under the same key** when answered, `android.callPerson` + `people.list` with the contact's
  lookup URI ("by contact link"), flags ONGOING|FOREGROUND_SERVICE (so "Skip ongoing" silences calls,
  the editor warns), a full-screen intent while ringing. Hanging up does not stop an alarm (the person
  may still be asleep). A missed call is a new notification per call (tag
  `MissedCall_content://call_log/calls/<n>`, category missed_call, title = name or number) and fires
  again; the editor suggests a cooldown. A number the phone app did not resolve (national format on an
  emulator set to US) is the title, matched by number. Renaming a contact that lives only on the phone
  changes its lookup key (the `0r<id>-<name>` part), so the link stops matching; the number still did.
  Test contacts: `content insert --uri
  content://com.android.contacts/raw_contacts --bind account_type:n: --bind account_name:n:`, then data
  rows with `mimetype:s:vnd.android.cursor.item/name` / `phone_v2`.
- **Calls (0.4.1): ringing or not, once per call.** 0.4.0 took any CallStyle "ongoing" (callType 2)
  for an answered call: it never matched a contact, and every such update stopped the alarm of its
  key. Samsung's in-call app (`com.samsung.android.incallui`, not the dialer) is said to post even a
  ringing call that way (web: a small GitHub project, One UI 9; Gadgetbridge for One UI 3-4: category
  call + ongoing) - the likely reason contact rules never fired on the owner's A17 (2026-12-01, report
  of #1237; not seen on a Samsung ourselves). `NotiEvent.ringing` now: ringing whatever else with
  callType 1/3, an answer button (`android.answerIntent`) or a full-screen intent; not ringing with the
  phone in a call (`AudioManager.getMode()` MODE_IN_CALL/IN_COMMUNICATION, no permission) or a timer
  (`android.showChronometer`), and without CallStyle on a channel named ongoing/outgoing; callType 2
  with none of that is ringing. Measured on the emulator (2026-12-01, `dumpsys audio` and the app's
  own log): MODE_RINGTONE while ringing, MODE_NORMAL while ringing on a silent phone (so "ringtone"
  is no test), MODE_IN_CALL once answered and from the first second of dialling out, already at
  the outgoing call's first post. Google's Phone calling out posts first **without** CallStyle on
  `phone_ongoing_call` (0.4.0 fired a contact rule on it, and the next update stopped the alarm),
  then "ongoing" "Dialing". Its ringing call often posts first with the number, then with the name
  (contact lookup) under the same key. `CallTracker`: a rule fires once per call key until the
  notification is removed; "answered" is a key seen ringing that is now not ringing. Calls skip the
  30 s cross-key dedupe (two calls in a row read alike, the more so when hidden, see below). A group
  summary of category call is not dropped. Every call (and missed call) logs its signals, its people
  and each rule's verdict ("fires", "another app", "an answered or outgoing call", "fired for this
  call already", ...): the way to learn what Samsung or WhatsApp really send. Typed numbers are
  `RuleContact`s with no name; a trailing `*` makes a prefix (`ContactMatch.startsWith`: country code
  split by the E.164 one/two/three-digit table, leading zeros of the national part dropped, a missing
  country code fits any). 0.4.0 reads them: whole numbers match there too, prefixes never.
  For calls and missed calls the text counts for names and numbers too (some phone apps put the caller
  there); for chats still only the title.
- **Android can hide a notification's text from a listener.** On API 35 the listener got
  "Sensitive notification content hidden" for some test texts with a digit (`B1-normal`;
  `mSensitiveContent=true` in `dumpsys notification --noredact`), never for one without. Such
  notifications all read alike: keywords cannot match them, and the dedupe takes a second one
  within 30 s for a repeat. Keep digits out of test texts. **Callers' numbers too** (2026-12-01): the
  ringing and missed-call notifications of unknown numbers (`(650) 555-0199`, `(415) 555-0123`) mostly
  reached the listener as title "Phone" + that text, with no people and no answer button (callType and
  the full-screen intent stayed); a saved contact's post with the name did not. So a typed number or
  prefix cannot match such a call. `Ranking.hasSensitiveContent()` is not public in API 35; the log
  shows the text. Only a system or role permission gets the real content: a CallScreeningService (call
  screening role) would see unknown callers' numbers - not built.
- **Webhooks go through a queue (task #1404, after 0.4.1).** Before, a call failing with an
  exception was tried once more after 5 s; a 503 (AutoAI's `/api/notify` answers that until its
  device has polled) or the process ending lost it. Now `Webhook.prepare` makes the finished call
  (URL, method, headers with Content-Type, body; #1405's JSON-or-text decision unchanged), and
  `WebhookQueue` saves it before the first attempt. Retried: no connection (IOException, but not
  MalformedURL/Protocol), 429, 5xx, no valid status; backoff 5 s doubling to 10 min, Retry-After
  (seconds or HTTP date) as a lower bound. Given up: other 4xx, and 3xx (see "Redirects" below; up
  to 0.4.1 that logged as success). No connection, 429 and 502-504 (and any Retry-After) pause the
  whole server (scheme://host:port) so it gets one call per pause and the rest follow oldest first; a 500 holds
  up only its own call, so one body the server chokes on does not block the others. At most 100
  waiting (the oldest is dropped) and 24 h from queuing; drops are logged grouped by reason. The log
  shows the server only, never path, query, headers or body (`Delivery.report`, tested); the one
  exception is where a redirect points.
  - The file is `no_backup/webhook_queue.json`: it holds tokens, so it is outside every backup,
    deleted when nothing waits, and an unreadable one is deleted, not kept as a copy.
  - While the process lives, a timer on the sending thread sends; `WebhookJob` (JobScheduler id 2,
    `Watchdog` has 1 and 3; persisted, NETWORK_TYPE_ANY, minimum latency = the next due time) sends when
    it does not. Scheduling the id of a running job stops that job, so a run calls `jobFinished`
    before it schedules the next. **Network constraints need ACCESS_NETWORK_STATE** from targetSdk
    34 on (a normal permission, granted at install), as does the default network callback that
    sends as soon as a network is back.
  - Offline (`activeNetwork` null or without INTERNET; not "validated", a LAN webhook works on a
    Wi-Fi without internet) nothing is tried and no attempt counts.
  - Delivery is at least once: a timeout after the server took the call sends it again.
  - The editor's *Send test* (`Webhook.test`) does not queue: one attempt, its result in a toast.
  - **Its times are `Moment`s (AutoAI task #1437).** Before, `created`, `nextAt` and the server pauses
    were wall clock times: a clock set back a day held every waiting call for a day and sent it a day
    late, one set forward a day dropped them all as too old. Now
    `PendingCall.created` is a `Moment` and every pause a `Wait` (its start as a `Moment` and its length;
    `Wait.left`): within a boot only the clock since boot counts. After a reboot the wall clock does,
    but a pause is over that long after the boot at the latest, and the 24 hours 24 h after it. The
    timer (System.nanoTime) and the job's minimum latency wait by the clock since boot anyway.
  - **Put on today's clocks** (`Outbox.rebase`, `Moment.rebased`) at the start and at every run: the
    wall readings move to what the clock reads now, and a time from an earlier boot moves into this one
    (clock since boot below 0). The file is written when one moved by more than a minute or into this
    boot. So a clock put right (or set) before a reboot does not count after it - unless it was set
    after the last run, or by the reboot itself, which nothing tells from the time the phone was off
    (the emulator takes the host's time at every boot: a clock set back a day before `adb reboot` makes
    whatever waits a day older, so a test of a reboot sets the clock right first). Without a boot count
    (-1) a time from an earlier boot keeps its own clock since boot, the only sign of a reboot then.
  - **Retry-After as an HTTP date** counts from the answer's own `Date` header where it has one
    (`Delivery.retryAfter`), else from the phone's clock: a phone a day behind read any date as a
    day's pause (cut to 24 h), and the call waited until it was dropped.
  - **Format 1** (the file's first form, builds after 0.4.1 only, never released) is read as of the
    first start (`Moment.fromWallClock`, `Wait.fromWallClock`): a call as long ago as the wall clock
    says (ahead of the clock: now, so its 24 hours start then; over 24 h by it: dropped, as before), a
    pause as much as the wall clock says is left but at most 10 min (the longest backoff: a longer
    Retry-After is cut once, the server can say it again), a call never tried at once. The start writes
    format 2 at once, so the next one does not read the old times again. A build with format 1 reading
    format 2 leaves every call out (it reads `created` as a number): a downgrade loses what waits.
  - Unit-tested (`WebhookClockTest`, `OutboxTest`, `MomentTest`). Verified on the emulator (2026-12-05,
    API 35, debug build, `umai_test` with `-read-only`, a local test server answering from a list): a
    format-1 file with three calls was format 2 at once after the start, the due call went out at once
    ("Sent 2 min after the notification"), the waiting one kept what was left of its pause (85.7 of
    90 s). The clock set back a day while two waited: a Retry-After of 40 s came after 41 s, the next
    answer's Retry-After date (the phone a day behind the server's `Date`) after 31 s, the other call
    on time, and the log read "Got through on attempt 3, 2 min after the notification". A 503 with
    Retry-After 120 s, then `adb reboot` (boot count 16 -> 17, the clock right): sent 120 s after the
    first attempt. A start in boot 17 moved a file's boot-16 times into boot 17 (to the boot, as its
    uptime was more than the wall clock said). Right after the reboot the debug build's `App.onCreate`
    ran ~20 s after its process started (class verification on the loaded emulator): the file is
    rewritten only then.
  Verified on the emulator (2026-12-05, API 35, a second AVD beside a running `umai_test`, a local
  test server): 503, 503, 429 with Retry-After 8 s, 200 came at 0, 5, 15 and 35 s, the log said
  "will retry" once and "Got through on attempt 4"; a process killed after a 503 with Retry-After
  20 s (listener disallowed) was started again by the job and delivered once; offline the call
  waited with 0 attempts, the job waiting for CONNECTIVITY, and went out within a second of the
  network coming back; a 404 was sent once and given up; the queue file was gone afterwards, the job
  cancelled, and `log.json` held none of the URL's path, query or the Authorization header.
- **Redirects: only a GET is followed (AutoAI task #1412).** Android's HttpURLConnection, left to
  itself, sends a POST or PUT answered with 301, 302 or 303 on as a GET without its body (headers,
  Authorization included on the same host), and the 200 to that logged as delivered (measured on
  the emulator, API 35; 307/308 and http->https it does not follow). The JVM of the unit tests
  does otherwise (HttpRetryException with a fixed-length body), so a test cannot show Android's
  way. `WebhookQueue.attempt` therefore sets `instanceFollowRedirects` for a GET only; the
  updater's requests follow as before. A 3xx is given up, not retried: the retry would send the
  same request to the same URL, and a server may have acted on a POST before redirecting
  (post/redirect/get). `Delivery.redirectNote` adds where it points to the log: server and path
  masked by `Credentials`, never user info or query. Not covered: a GET that is followed to
  something like a login page that answers 200 still counts.
  Verified on the emulator (2026-12-05, API 35, debug build, a local server): POST 301/302/303/307/308
  and PUT 302 sent once and given up with the address; GET 301/307 followed and delivered; GET and
  POST to https given up with the address; no Location; *Send test*.
- **Webhook passwords and tokens never leave the phone (AutoAI task #1413).** config.json is the one
  file Android's backup carries, so it holds them only as markers `{secret:<id>}`; the values are in
  `secrets.json` (`ConfigKeeper`'s vault, in no backup rule, `BackupRulesTest`). The id is random, so
  neither the backup nor an export says anything about the value; a value keeps its id from save to
  save (looked up in the vault), the vault is written before config.json and keeps what the old
  config.json names until the new one is written, then drops what no rule uses. lastgood/restore/broken
  stay on the phone and hold the values themselves, so a restore after a loss brings them back.
  - Why markers and not a second, clean file in the backup: Android filters a restore by the
    *installed* app's rules, so a new file name would have made every backup taken before restore
    nothing. Now an old backup (tokens written out) restores, and `ConfigKeeper.load` splits it at once,
    as it does with a config.json from before; the same for an imported old export after its save.
  - Export = config.json's form, so importing its own export on the same phone fills everything back
    in (by id). Elsewhere, or once the token was changed since: the marker stays, the rule card and
    the editor say so, the log says so at every start, and `Webhook.send` refuses (a server would only
    see the marker). Device transfer carries no tokens either: one rule for all. Copies outside
    Android's backup (root backup apps, maybe OEM transfer tools) copy secrets.json as they like.
  - What counts (`Credentials.inUrl/inHeaders/inBody`): `user:password@`, a Telegram bot token, the
    segment after `/key/` `/token/`, query values, headers and JSON/form fields *named* like a
    credential (token, secret, passw, apikey, key, auth, ...: `isSecretName`), and any value that
    *looks generated* (`looksLikeKey`: >= 12 letters and digits, both, a change between digit/capital/
    small at least every third character, or hexadecimal from 16 on). Placeholders never count. Words
    with a number ("myPhoneAlerts2024") and dates do not; an ntfy topic is a name, not a token.
    Over-detection costs a re-entry after a restore, under-detection a token in the backup.
  - Logs: up to 0.4.1 the webhook's log entry carried the rule's whole URL as its text, and error
    messages as they came (Android's HttpURLConnection quotes a bad header value,
    `MalformedURLException` the URL). With the queue (#1404) the log names the server only; the error
    message is masked where it is made, `Attempt.failed(e, call)` (`PendingCall.mask`), so log,
    logcat and the queue's `last` all get it masked. A refusal (`Webhook.send`/`test`) names the
    server too. Neither config.json's nor the queue file's org.json exception goes to logcat: its
    message is the whole file. Old entries are masked when the log is read (`Credentials.maskOldEntry`):
    their URL is the entry's *text*. The first version of this looked in `pkg` and masked nothing; a
    hand-written fixture had hidden that, so take such fixtures from the code that wrote the old file.
  - The http:// warning (`inClear`) is shown under the URL and once more on save when the webhook
    changed; it never blocks. Local servers (Home Assistant, AutoAI's test server) get it as well.
  Verified on the emulator (2026-12-05, API 35, debug build, a second AVD): a config.json with a
  Telegram bot token and a Bearer token split at the first start (lastgood keeps them), failed
  webhooks with the token masked in log.json, nothing in logcat; `bmgr backupnow`
  + `pm clear` + `bmgr restore 1 <pkg>` brought back config.json alone, without tokens; both rules then
  showed the hint, their webhooks were refused with a log entry; a token typed in again (after the
  http:// dialog) went to secrets.json only, and the unused marker left it.
  After the rebase onto the queue (same day): a debug build of v0.4.1 wrote its own log entry with the
  bot token, the branch's build over it (`install -r`) masked it and split config.json; the queued
  calls' entries named the server only, no token in log.json or logcat; without secrets.json both
  webhooks were refused and nothing queued; a broken queue file left nothing of itself in logcat.
  A header Android refuses was not provoked on the device (unit-tested only).
- **local.properties needs escaped backslashes** (`sdk.dir=D\:\\Android\\sdk`);
  an unescaped path fails with a German "Syntax für den Dateinamen" IOException.
