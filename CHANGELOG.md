# Changelog

What changed in WakeOnNoti, newest first. New changes go under *Unreleased*, in plain words and
without formatting: the app shows a release's note as plain text. `scripts/publish.ps1` takes the
note from there (unless `-Notes` gives one) and files the entries under the version it releases.

AutoAI, named below, is an AI advisor app that is still in closed beta.

## Unreleased

## 0.4.2 - 2026-12-10

- Was ankam, während der Benachrichtigungs-Listener getrennt war, läuft nach dem Wiederverbinden durch deine Regeln (wenn es höchstens 30 Minuten alt ist und noch angezeigt wird). Abklingzeiten gelten auch nach einem Neustart der App.
- Webhooks, die nicht ankommen, werden gespeichert und bis zu 24 Stunden lang erneut gesendet. Umgeleitete POST/PUT-Webhooks schlagen jetzt mit Hinweis im Log fehl, statt ohne Inhalt als zugestellt zu gelten.
- Passwörter und Tokens von Webhooks bleiben auf dem Handy: nicht in Exporten, im Android-Backup oder im Log. Vor http:// gibt es eine Warnung.
- Eine unlesbare Einstellungsdatei wird gemeldet, die letzten guten Regeln lassen sich wiederherstellen. Einstellungen einer neueren Version werden nicht beschnitten.
- Weckt Android den Alarm nicht, klingelt eine Ersatz-Benachrichtigung statt eines App-Absturzes. Lange Alarme halten das Handy bis zu 12 Stunden wach.
- Die Statusliste warnt, wenn "Nicht stören" den Alarm stumm schaltet, und zeigt, ob der Keep-alive-Dienst wirklich läuft. Ein verlorener Listener wird zuverlässiger repariert; abgeschalteter Benachrichtigungszugriff wird nur einmal gemeldet.
- Eine Benachrichtigung, die bleibt und sich ständig ändert (Musik, Navigation), ist nur noch ein Eintrag im Log und verdrängt nichts mehr. Das Log wird deutlich seltener geschrieben.
- Ein Regex, der länger als eine Sekunde braucht, gilt als kein Treffer, statt die App einzufrieren. Zurückgestellte Uhr hält Abklingzeiten, Reparaturen und Update-Prüfungen nicht mehr auf.
- Updates: Das Hängen bei "Wird installiert" ist behoben. Ab Android 12 installieren Updates nach diesem ohne Android-Rückfrage (die App schließt sich, eine Benachrichtigung meldet das Update). Ein Update wird nur über https mit passender Prüfsumme installiert.
- Für Android 16 gebaut. Zwei neue Berechtigungen, die Android ohne Nachfrage erteilt: Netzwerkstatus (für wartende Webhooks) und Updaten ohne Rückfrage.

## Details of 0.4.2

(The English entries below say the same in more detail; the note above is what the app shows.)

Alarms, rules and webhooks:
- What came while the notification listener was disconnected goes through your rules once it is
  back, if it still shows and is at most 30 minutes old. The log says what was too old.
- Cooldowns now also hold when the app restarts.
- A webhook that does not get through is kept and sent again, for up to 24 hours.
- A redirected POST or PUT webhook now fails, and the log says where it points. Before, it could
  arrive without its body and still count as delivered.
- A webhook body counts as JSON only if it really is JSON. One such as {title}: {text} now goes out
  as plain text, unescaped.
- A notification dismissed and back with the same words within 30 seconds is no longer ignored
  for as long as it stays: after those 30 seconds its next update counts again.
- If Android refuses to start an alarm, a fallback notification rings instead of the app crashing.
- Alarms set to ring for over an hour, or until stopped, now keep the phone awake while they ring,
  for up to 12 hours (before: one hour).
- A regular expression that takes more than a second counts as no match instead of freezing the app.
- Smaller fixes: a sender such as "Anna" is no longer dropped from the title in the group
  "Annabell's party"; a space in a webhook URL placeholder is sent as %20; the rule editor says how
  ^ and $ work with "anywhere" and offers "Whole words only" for the cancelling words next to
  patterns.

Status and reliability:
- The status list warns when Do Not Disturb would mute the alarm.
- It also says whether the keep-alive service really runs, and if not, why.
- The background check now stays awake long enough to repair a lost notification listener.
- Switched off notification access is reported once, not again and again.
- A notification that stays and keeps changing, such as a music player's or navigation's, is one
  entry in the log now, so it no longer pushes everything else out of it.
- Setting the phone's clock back no longer holds up cooldowns, repairs or update checks.
- On Xiaomi, Huawei, Honor, OnePlus, Oppo, realme and vivo phones, a tip now says what to allow so
  that the phone does not stop the app.

Settings and privacy:
- Webhook passwords and tokens stay on the phone: they are not in exports, Android's backup or the
  log. The editor warns before one would go over plain http://.
- An unreadable settings file is reported, and the last good rules can be restored.
- Settings from a newer WakeOnNoti are left as they are instead of being cut down.

Updates:
- Fixed: an update could hang at "Installing".
- On Android 12 and newer, updates after this one install without Android's confirmation prompt:
  the app closes, and a notification says it was updated.
- An update is installed only if it came over https and matches the release's checksum.

Under the hood:
- Made for Android 16, with newer build tools and libraries.
- Far fewer writes to the phone's storage.
- Two new permissions that Android grants without asking: network state (for waiting webhooks) and
  updating without a prompt.
- More automated tests, run on every change, and stricter checks before a release.

## 0.4.1 - 2026-12-01
- A contact rule fires while the phone rings, once per call, and not for answered or outgoing calls.
- Rules take typed phone numbers and area or country codes.
- The log shows what a call's notification carried; tap an entry to see all of it.

## 0.4.0 - 2026-11-30
- Rules can be limited to contacts picked from your phone, without the contacts permission.
- Answering a call stops the alarm it started.

## 0.3.0 - 2026-11-06
- AutoAI's inbox, board and forwarding moved out of WakeOnNoti into AutoAI's own app.

## 0.2.9 - 2026-11-06
- New rule option "Skip ongoing notifications", for music players, navigation and timers.

## 0.2.8 - 2026-11-04
- The AutoAI token is stored encrypted and is no longer part of exports or backups.

## 0.2.7 - 2026-11-03
- Android's backup carries rules and settings only, not the phone's AutoAI device id.

## 0.2.6 - 2026-11-03
- AutoAI inbox: more reliable delivery.

## 0.2.5 - 2026-11-03
- AutoAI inbox: an optional note with every answer.

## 0.2.4 - 2026-11-03
- AutoAI inbox: a reload button and automatic re-sync.

## 0.2.3 - 2026-11-03
- The warning about pausing unused apps shows only when it can apply.

## 0.2.2 - 2026-11-03
- A lost notification listener is noticed and repaired.
- AutoAI's task board on the phone.

## 0.2.0 - 2026-11-01
- AutoAI's inbox on the phone (optional): urgent items ring the alarm.

## 0.1.3 - 2026-10-29
- A volume for each alarm, with a preview.

## 0.1.2 - 2026-10-29
- Updates also download on IPv6-only mobile data.

## 0.1.1 - 2026-10-29
- Clearer wording around AutoAI.

## 0.1.0 - 2026-10-29
- First release: rules for apps and words, alarm, webhook and AutoAI actions, a notification log,
  backup and self-update.
