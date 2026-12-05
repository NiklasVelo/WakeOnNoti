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
  - **from contacts or numbers** – optionally only notifications from contacts you pick from the
    phone's own contact list, or from numbers you type in: a whole number, or a prefix such as an
    area or country code (`030`, `+49 30`, `+43`) for callers who are not in your contacts. A call,
    a chat or an SMS fits when it shows the contact's name or the number in its title (a call: also
    in its text), or names the contact itself, as Google's Phone app does for a caller. For
    example "when Mum calls, ring". A ringing call fires once, however often the phone app updates
    its notification; answering stops the alarm it started; a call this phone makes never fires a
    contact. A call nobody answers fires once more as a missed call; a cooldown of about 2 minutes
    makes that one alarm
  - **contains** – any / all of your words, or regular expressions; in the title,
    the text, or anywhere; optionally case-sensitive or whole words only. A regular expression
    that is not done within a second counts as not matching, and the log says so; it sees the
    first 8000 characters. For a regular expression *anywhere* is one text, title first: `^` is
    the start of the title and `$` the end of the text (`(?m)` makes them every line's)
  - **but not** – words that cancel the match; plain words also next to regular expressions,
    where *whole words only* is for them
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
    `{rule} {app} {package} {title} {text} {time}` are filled in. One that does not get through
    is sent again later, for up to 24 hours ([delivery](#webhook-examples)). The editor warns (and
    asks once more when you save) if a password or token would go over plain `http://`
- **Log** – every incoming notification (kept only on the phone) and every rule that
  fired. A notification that stays and keeps changing (a music player, navigation) is one entry,
  with how often it changed. A call also lists what its notification carried and what each rule
  made of it. Tap an entry to see all of it, long-press to copy it, *+ Rule* builds a rule from a
  notification.
- **If the rules cannot be loaded** – should the settings file ever be unreadable, WakeOnNoti
  does not just start empty: a notification and the log say so, and *Settings* offers to **Restore**
  the last state that was read or saved correctly, or to **Discard** it. The offer stays until you
  choose, also if you have added new rules in the meantime (restoring replaces those). This copy
  lives only on the phone; it is no substitute for an export.
- **Backup** – export / import all rules and settings as a JSON file. Android's own backup
  (Google backup, moving to a new phone) carries the same rules and settings; the log stays on
  the old phone. Files from versions before 0.3.0 still import: their settings for AutoAI, an AI
  advisor app in closed beta that WakeOnNoti no longer connects to, are ignored, and a rule's
  AutoAI action is dropped with a note in the log. Files from before 0.4.0 import unchanged (their
  rules are from anyone). The other way round does not work: a version before 0.4.0 does not know
  contacts and would fire such a rule for everyone; 0.4.0 knows typed whole numbers, but a prefix
  never fits there.
- **Settings from a newer version** – a file that says it comes from a newer WakeOnNoti than the
  one reading it is not cut down in silence. Importing one tells you first that what this version
  does not know is left out. Should the app's own settings be from a newer version, they are read
  as far as possible and **left as they are**: Home and *Settings* say so, changes are not saved,
  and *Export* gives you the file as it is. Updating brings everything back; *Stay on this
  version* (or an import) writes over it. Versions up to 0.4.1 do not check this.
- **Webhook passwords and tokens stay on the phone** – neither the export nor Android's backup
  (nor the transfer to a new phone) carries them: where one was, the file says `{secret:…}`. This
  phone fills them back in when you import its own export; on another phone the rule says which
  webhook needs its password or token again, and that webhook is not sent until you enter it.
  What counts: the password in `user:password@`, a Telegram bot token, the part after `/key/` or
  `/token/`, a query value like `?token=` or `?api_key=`, the `Authorization` header (after
  `Bearer` / `Basic`) and any header named like a token or key, JSON or form values named like
  `password` or `token`, and any long generated-looking value (Discord's, Slack's or Home
  Assistant's webhook keys). An older version importing such a file sends `{secret:…}` as it is.

For chat apps only the *newest* message is matched, and a notification that is merely
updated in place (same content) does not fire again – so one "wake up" rings once, not on
every later message in the same chat. More on repeats under [Limits](#limits).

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

**Typed numbers and prefixes** (*+ Number*) are compared however they are written: spaces,
dashes, brackets, `+49`, `0049` and a leading `0` do not matter, so `+49 30` fits `030 1234567`
and `+49 30 1234567`. A prefix with a country code also fits numbers shown without one (calls
from within the country). Limits:

- **Saved contacts usually show only their name**, so a number or prefix cannot see them; pick
  the contact instead. (Some phone apps show the number for a moment before the name: then a
  prefix can fire for a saved contact too.)
- **Android 15 and later can hide a caller's number from WakeOnNoti.** Android takes some
  numbers for one-time codes and gives apps like this one only "Sensitive notification content
  hidden" (seen on the emulator for most unknown numbers). The log shows when that happened;
  such a call fires rules without a contact or number, but no prefix can match it.

### Calls

A call counts as *ringing* when its notification says so (Android's call style "incoming", an
answer button, or a full-screen screen for the lock screen), or when the phone is not in a
call yet; it counts as answered or outgoing once the phone is in a call (read from the audio
mode, no permission needed), or shows a call timer. Only a ringing call fires a contact or
number. Every call notification writes its details to the log – open it after a test call to see
why a rule fired or did not.

## Limits

- **The same words within 30 seconds** – one app saying the same thing (title and text) is news at
  most once in 30 seconds, whichever notification carries it. So a notification you swipe away that
  comes straight back stays quiet; once the 30 seconds are over it counts as new again. It does not
  fire by itself then: the app has to post it again. The same goes for a text that changes and
  changes back. A second, identical notification that appears within the 30 seconds while the first
  is still showing (a phone and a watch copy) stays quiet as long as it does not change. A repeat
  held back this way is not in the log either. In a chat, the same words sent again are a new
  message, and calls are left out of all this.
- **Cooldown and restarts** – a rule's cooldown still holds after Android restarted the app, after
  an update and after a reboot (versions up to 0.4.1 forgot it). The 30 seconds above are not kept
  across a restart of the app.
- **The log** holds the newest 200 entries, each with at most 2000 characters of text. To spare the
  storage, entries that only say a notification came are saved in batches, at most once a minute
  while they keep coming; fired rules, errors and other entries within a few seconds. The log screen
  always shows all of them. But if the app is killed outright (*Force stop*, `adb install`, Android
  short of memory), the *Notification* entries of up to the last minute can be missing afterwards,
  other entries those of the last few seconds.
- **While the listener is disconnected** nothing fires. Afterwards only what is still showing and at
  most 30 minutes old is caught up ([more](#if-alarms-dont-fire)).
- **Hidden content** – Android 15 and later can replace what a notification says with "Sensitive
  notification content hidden", for what it takes to be a one-time code. Keywords cannot match such
  a notification, and two of them look alike to the 30 seconds above.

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
button (if Play Protect objects there as well, the same two ways work). On Android 12 and
newer, updates after the first one install without Android's confirmation prompt: the app
closes, and a notification says it was updated. An update is only installed if it was loaded
over `https://` and has exactly the SHA-256 checksum the release names; otherwise the download
is deleted and the app says why.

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
WakeOnNoti (unless it was a [repeat](#limits), or logging notifications is off): use
*Settings → Repair notification listener*, check battery optimization, and consider turning on
the **keep-alive service** (a silent permanent notification that stops Android from killing the
app). While it is switched on, the status list says whether it really
runs. If it does not, the line has a **Start** button and says why, where Android gave a reason:
it refused the start, or quietly ignored it (as it does for apps whose battery use is
restricted). A refused or ignored start is in the log too. A *Notification* entry without a
*Rule fired* line means the rule did not match – compare its text with your keywords. For a call
the entry itself says, rule by rule, why it did not fire (tap it to see all of it). No entry at
all for a call: check that WakeOnNoti may receive *real-time* notifications: Android 12+ lets you
limit the notification types an app with notification access gets (on stock Android *Settings →
Notifications → Device & app notifications → WakeOnNoti*), and a ringing call is one of those.

The home screen always says whether the listener is connected ("Listening since …"). Under
the hood WakeOnNoti checks the connection with Android every 2 minutes, on every app start
and from a 15-minute background job. When it is gone it reconnects it by itself, and if
that fails you get a notification saying so. Once it is back, what came in the meantime and is
still showing goes through your rules, if it is at most 30 minutes old; an older one fires
nothing (no alarm, no webhook), and the log names the rules it would have fired. What it cannot
fix from inside the app:

- **Notification access** turned off – you get a notification, once each time it is switched off,
  and the status card says so for as long as it is off.
- **Do Not Disturb** mutes the alarm, sound and vibration, in two cases: *total silence*, and
  *priority only* with *Alarms* switched off. The status card warns of both, also while Do Not
  Disturb is off but set to block alarms, with a button to its settings. A schedule or mode with
  settings of its own is only seen while it is on.
- **Samsung**: One UI puts apps to sleep that you have not opened for a few days, and a
  sleeping app gets no notifications. *Settings → Battery → Background usage limits →
  Never sleeping apps → add WakeOnNoti*, and set *App info → Battery* to *Unrestricted*.
- **Xiaomi (also Redmi and POCO), Huawei, Honor, OnePlus, Oppo, realme, vivo**: these can stop
  background apps by rules of their own. Allow *Autostart* (also called *Auto-launch* or *App
  launch*) and unrestricted battery use for WakeOnNoti, in *App info* or the phone's security app,
  and check that notification access stays on. Names and places differ by maker and Android
  version. On these phones the app shows this hint under *Settings → Status*, and on the home screen
  while the listener is disconnected.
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

A body that is a JSON object or array with its placeholders filled in is sent as
`application/json`, and the placeholders are JSON-escaped, so quotes in a message cannot break
it. Any other body, like ntfy's `{title}: {text}`, is plain text (`text/plain`) and goes out
unescaped. This is decided by your template alone, tried with `0` in every placeholder: a
placeholder without quotes (`{"count": {text}}`) counts as JSON too, but then the notification
has to hold something that is JSON there, such as a number. A template with a slip in it (a
trailing comma, single quotes) is not JSON and goes out as plain text. `Content-Type` is set
for you unless you give one. Placeholders in the URL are URL-encoded, a space as `%20`.

**Delivery.** A webhook that does not get through is kept and sent again, also after the app was
closed or the phone restarted. Without a connection, or when the server answers 429 (too many
requests) or 5xx (a server error), it is tried again after 5 s, 10 s, 20 s and so on, at most
10 minutes apart, and never sooner than the server asks (`Retry-After`). Without any network
nothing is tried: it goes out as soon as there is one again. Only a 2xx answer counts as
delivered. Any other one would only come again, so it is not repeated: 4xx such as 401 or 404
(check the URL and the token), or a redirect (3xx). A server that is down gets one call at a time;
the others wait and follow oldest first once it is back. A webhook is dropped after 24 hours, and
the oldest also makes room when 100 are waiting; the log says so. The log shows only the server
(`https://host:port`), never the rest of the URL, the headers or the body, and an error message
that quotes a password or token shows `***` instead. A server that answered too late may get a call
twice. *Send test* in the editor tries once, right away, and only shows the result.

**Redirects.** A POST or PUT is never sent after a redirect: Android would turn it into a GET
without its body, or not follow at all. A GET goes along to the new address and counts by what
answers there, except where Android does not follow, such as from `http://` to `https://`. A
redirect that is not followed fails, and the log says where it points (`Redirects to https://…`):
if that is the right address, put it into the webhook's URL. That one address is shown with its
path, but without its query (`?…`) and with passwords and tokens as `***`. A server that answers a
POST it has already taken with a redirect shows up as failed too; it is not sent again.

## Privacy

Nothing leaves the phone unless one of *your* rules sends it (webhook). The log and the
settings live in the app's private storage. Webhook passwords and tokens are kept apart from the
rest and never go into an export or Android's backup, nor into the log. A contact you pick into a rule (its name, the
number you picked and Android's key for it) is part of that rule, so it is also in your exports
and in Android's backup of the rules. WakeOnNoti cannot read any other contact. Webhooks still
waiting to be sent are kept in the app's private storage, outside Android's backup, until they got
through or were dropped (24 hours at most). The only other network request is the update
check against this repository.

## Building

Android Studio, or: JDK 17 + Android SDK Platform 37.1, then `gradlew assembleRelease`.
Without the owner's signing key the release build is signed with your debug key – it runs
fine, but cannot update an install of the published APK (Android requires the same key).

Releases: `powershell -File scripts\publish.ps1 -Bump patch -Notes "what changed"` bumps
`VERSION`, builds and signs the APK, commits it to `release/`, creates the GitHub release,
and finally publishes `release/version.json` – the manifest the app's updater reads.
It releases only a clean, tested state: on `main`, nothing uncommitted, level with
`origin/main` (commit and push first), unit tests green and lint without errors.
`-DryRun` runs these checks and stops.

## Roadmap

- **Google Play release** – the only way to install without the Play Protect step, and the
  easiest install for everyone. The GitHub APK stays available alongside it.

## License

MIT – see [LICENSE](LICENSE).
