# WakeOnNoti

Rings an alarm – or calls a webhook – when a notification on your Android phone
matches rules you set. A small, open-source alternative to
NotiAlarm, built to keep working: the classic failure of these apps is that Android
quietly stops delivering notifications to them, and WakeOnNoti checks for exactly
that and repairs it.

**[⬇ Download the latest APK](https://github.com/NiklasVelo/WakeOnNoti/raw/main/release/WakeOnNoti.apk)**
· [all releases](https://github.com/NiklasVelo/WakeOnNoti/releases)

Android 8.0 or newer. Once installed, the app updates itself: it offers new versions
with an **Install update** button, and your rules and settings are kept.

> **Expect Google Play Protect to block the install.** It blocks every app from outside
> the Play Store that reads notifications – which is what WakeOnNoti does. Turning off
> Play Protect scanning for the moment of the install gets around it:
> [how to install](#installing). A Play Store release is planned to make this go away.

## What it does

- **Rules**, as many as you like, each with its own outcome:
  - **from** – any app, or only the apps you pick
  - **from contacts** – optionally only notifications from contacts you pick from the phone's
    own contact list: a call, a chat or an SMS that shows the contact's name or number in its
    title, or that names the contact itself, as Google's Phone app does for a caller. For
    example "when Mum calls, ring". Answering the call stops the alarm it started (with phone
    apps that report the call as answered, such as Google's Phone). A call nobody answers fires
    once more as a missed call; a cooldown of about 2 minutes makes that one alarm
  - **contains** – any / all of your words, or regular expressions; in the title,
    the text, or anywhere; optionally case-sensitive or whole words only
  - **but not** – words that cancel the match
  - **skip ongoing** – optionally leaves out ongoing notifications, such as music players,
    navigation and timers, which would otherwise fire with every change
  - **cooldown** – optional minimum time between two firings
- **Actions** – one rule can do several:
  - **Alarm** – loops a sound on the *alarm* stream (so silent mode does not mute it),
    vibrates, shows a full-screen Stop screen over the lock screen, and stops by itself
    after N minutes if you want. Each alarm rings at its own volume (1–100 %, with a
    preview while you set it) or at the phone's alarm volume; your volume setting is put
    back afterwards
  - **Webhook** – GET/POST/PUT to any URL with your own headers and body;
    `{rule} {app} {package} {title} {text} {time}` are filled in
- **Log** – every incoming notification (kept only on the phone) and every rule that
  fired. Tap a notification to build a rule from it.
- **Backup** – export / import all rules and settings as a JSON file. Android's own backup
  (Google backup, moving to a new phone) carries the same rules and settings; the log stays on
  the old phone. Files from versions before 0.3.0 still import: their settings for AutoAI, an AI
  advisor app in closed beta that WakeOnNoti no longer connects to, are ignored, and a rule's
  AutoAI action is dropped with a note in the log. Files from before 0.4.0 import unchanged (their
  rules are from anyone). The other way round does not work: a version before 0.4.0 does not know
  contacts and would fire such a rule for everyone.

For chat apps only the *newest* message is matched, and a notification that is merely
updated in place (same content) does not fire again – so one "wake up" rings once, not on
every later message in the same chat.

### Contacts: what matches, and what does not

WakeOnNoti asks for **no contacts permission**. The phone's own contact picker hands over only
the contact you pick, once, and the rule keeps its name, the number you picked and Android's key
for it. Pick the same contact again to add another of its numbers. A rule's contact fits when
the app names the contact as the sender or caller, when a matching number is in the title (however it is
written: `+49 171 …`, `0171 …`), or when the contact's name is in the title as whole words
(“Anna” does not match “Annalena”). A name that appears only in the text does not count: in
somebody else's chat it is not that person writing. When a rule fires, the log says which
contact matched and how (by contact link, number or name). Limits:

- **Renamed contacts** keep their old name in the rule until you pick them again. Calls still
  match by the number. A chat showing the new name does not, so pick the contact again after
  renaming it.
- **Same or contained names**: a rule for “Max” also fires for “Max Mustermann” or a second
  contact called Max, because the title only says the name. Pick the contact with its full name.
- **Apps without the name in the title**: an app that shows the sender only in the text, or
  under a nickname of its own, cannot be matched by name. Use a keyword rule for those.

## Installing

Google Play Protect will most likely refuse the APK with
*"This app can request access to sensitive data. This can increase the risk of identity
theft or financial fraud."* (German: *„Diese App kann Zugriff auf sensible Daten anfordern.
Dadurch kann das Risiko für Identitätsdiebstahl und Finanzbetrug steigen."*)

That is Play Protect's **enhanced fraud protection**. It blocks every app that is downloaded
through a browser, messenger or file manager *and* wants notification access (or SMS or
accessibility), because banking malware uses those to read one-time codes. It goes by the
permission, not by who made the app, and there is no "install anyway" button. Reading
notifications is the whole point of WakeOnNoti, so it is affected however it is built.
Two ways around it:

- **On the phone:** Play Store → profile picture → *Play Protect* → ⚙ → turn off
  *Scan apps with Play Protect*. Install the APK, then **turn scanning back on**.
- **From a PC with adb:** turn on *Developer options → USB debugging*, connect the phone,
  then run `adb install WakeOnNoti.apk`. This also skips the "restricted settings" step
  under Setup.

You only do this once: later versions arrive through the app's own *Install update*
button (if Play Protect objects there as well, the same two ways work).

## Setup

1. Install the APK as described above.
2. Open WakeOnNoti. A red card lists what still needs permission; each item has a
   button that takes you to the right setting:
   - **Notification access** – required. If the switch is greyed out (Android 13+ does this
     for apps installed from a file): *Settings → Apps → WakeOnNoti → ⋮ → Allow restricted
     settings*, then try again.
   - **Notification permission** – to show the alarm.
   - **Battery optimization** – set to *Unrestricted / Don't optimize*. This matters most on
     Samsung, Xiaomi, Huawei, OnePlus & co., which otherwise kill background apps.
   - **Full-screen alarms** – so the alarm can show over the lock screen.
3. Tap **New rule** (or *Start from an example*), then **Test this rule now**.

### If alarms don't fire

Open the **Log** (list icon). No *Notification* entry means Android never delivered it to
WakeOnNoti: use *Settings → Repair notification listener*, check battery optimization, and
consider turning on the **keep-alive service** (a silent permanent notification that stops
Android from killing the app). A *Notification* entry without a *Rule fired* line means the
rule did not match – compare its text with your keywords.

The home screen always says whether the listener is connected ("Listening since …"). Under
the hood WakeOnNoti checks the connection with Android every 2 minutes, on every app start
and from a 15-minute background job. When it is gone it reconnects it by itself, and if
that fails you get a notification saying so. What it cannot fix from inside the app:

- **Notification access** turned off – the notification and the status card tell you.
- **Samsung**: One UI puts apps to sleep that you have not opened for a few days, and a
  sleeping app gets no notifications. *Settings → Battery → Background usage limits →
  Never sleeping apps → add WakeOnNoti*, and set *App info → Battery* to *Unrestricted*.
- **Pausing unused apps** (App info: *Pause app activity if unused* / *Manage app if unused*) –
  nothing to do while notification access is on: Android exempts WakeOnNoti by itself, which
  is why the switch is greyed out or, on Samsung, missing. The app only warns without access.
- Still nothing: turn notification access for WakeOnNoti off and on again.

## Webhook examples

| Service | URL | Method | Body |
|---|---|---|---|
| [ntfy](https://ntfy.sh) push to another device | `https://ntfy.sh/your-topic` | POST | `{title}: {text}` |
| Home Assistant webhook automation | `http://homeassistant.local:8123/api/webhook/<id>` | POST | default JSON |
| Telegram bot | `https://api.telegram.org/bot<token>/sendMessage?chat_id=<id>&text={app}: {text}` | GET | – |

In a body that starts with `{` or `[` the placeholders are JSON-escaped, so quotes in a
message cannot break it; `Content-Type` is set for you unless you give one. Placeholders in
the URL are URL-encoded. A failed call is retried once after 5 seconds; the result is in the log.

## Privacy

Nothing leaves the phone unless one of *your* rules sends it (webhook). The log and the
settings live in the app's private storage. A contact you pick into a rule (its name, the
number you picked and Android's key for it) is part of that rule, so it is also in your exports
and in Android's backup of the rules. WakeOnNoti cannot read any other contact. The only other network request is the update
check against this repository.

## Building

Android Studio, or: JDK 17 + Android SDK 35, then `gradlew assembleRelease`.
Without the owner's signing key the release build is signed with your debug key – it runs
fine, but cannot update an install of the published APK (Android requires the same key).

Releases: `powershell -File scripts\publish.ps1 -Bump patch -Notes "what changed"` bumps
`VERSION`, builds and signs the APK, commits it to `release/`, creates the GitHub release,
and finally publishes `release/version.json` – the manifest the app's updater reads.

## Roadmap

- **Google Play release** – the only way to install without the Play Protect step, and the
  easiest install for everyone. The GitHub APK stays available alongside it.

## License

MIT – see [LICENSE](LICENSE).
