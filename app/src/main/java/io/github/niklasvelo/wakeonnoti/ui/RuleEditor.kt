@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package io.github.niklasvelo.wakeonnoti.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.RingtoneManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.IntentCompat
import io.github.niklasvelo.wakeonnoti.actions.Webhook
import io.github.niklasvelo.wakeonnoti.alarm.SoundPreview
import io.github.niklasvelo.wakeonnoti.data.Credentials
import io.github.niklasvelo.wakeonnoti.data.MatchField
import io.github.niklasvelo.wakeonnoti.data.MatchMode
import io.github.niklasvelo.wakeonnoti.data.Rule
import io.github.niklasvelo.wakeonnoti.data.RuleAction
import io.github.niklasvelo.wakeonnoti.data.Store
import io.github.niklasvelo.wakeonnoti.engine.Matcher
import io.github.niklasvelo.wakeonnoti.engine.NotiEvent
import io.github.niklasvelo.wakeonnoti.engine.RuleEngine
import io.github.niklasvelo.wakeonnoti.engine.label
import kotlin.math.roundToInt

private fun lines(text: String) = text.lines().map { it.trim() }.filter { it.isNotEmpty() }

/** "a", "a and b", "a, b and c". */
private fun listing(items: List<String>) =
    if (items.size < 2) items.joinToString("") else items.dropLast(1).joinToString(", ") + " and " + items.last()

/** The passwords and tokens [rule]'s webhooks would send over plain http://. */
private fun inClear(rule: Rule) = rule.actions.filterIsInstance<RuleAction.Webhook>().flatMap { Credentials.inClear(it) }.distinct()

/** What "Test" sends: as if the rule's first app, contact (or number) and keyword had posted it. */
private fun sample(context: Context, r: Rule) =
    NotiEvent.sample(context, r.apps.firstOrNull(), r.keywords.firstOrNull(), r.contacts.firstOrNull()?.label)

@Composable
private fun Hint(text: String, error: Boolean = false) {
    Text(
        text, style = MaterialTheme.typography.bodySmall,
        color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 4.dp),
    )
}

@Composable
fun RuleEditor(initial: Rule, isNew: Boolean, onClose: () -> Unit) {
    val context = LocalContext.current
    var rule by remember { mutableStateOf(initial) }
    // the text fields keep what was typed; the rule gets the parsed lists on save
    var keywordsText by remember { mutableStateOf(initial.keywords.joinToString("\n")) }
    var excludesText by remember { mutableStateOf(initial.excludes.joinToString("\n")) }
    var cooldownText by remember { mutableStateOf(initial.cooldownSec.takeIf { it > 0 }?.toString().orEmpty()) }
    var confirmDiscard by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var confirmInClear by remember { mutableStateOf<List<String>>(emptyList()) }

    fun current() = rule.copy(
        name = rule.name.trim(),
        keywords = lines(keywordsText),
        excludes = lines(excludesText),
        cooldownSec = cooldownText.toIntOrNull()?.coerceAtLeast(0) ?: 0,
    )
    val dirty = current() != initial
    fun close() = if (dirty) confirmDiscard = true else onClose()
    /** [anyway]: the user saw that a webhook sends a password or token over http://, and saves all the same. */
    fun save(anyway: Boolean = false) {
        val r = current()
        // asked when a webhook changed, not at every save of a rule that has long been so
        val clear = inClear(r)
        if (!anyway && clear.isNotEmpty() && r.actions != initial.actions) {
            confirmInClear = clear
            return
        }
        Store.saveRule(r)
        onClose()
    }
    fun updateAction(i: Int, change: (RuleAction) -> RuleAction) {
        rule = rule.copy(actions = rule.actions.toMutableList().also { it[i] = change(it[i]) })
    }

    BackHandler { close() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (isNew) "New rule" else "Edit rule") },
                navigationIcon = { IconButton(onClick = { close() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                actions = { IconButton(onClick = { save() }) { Icon(Icons.Filled.Check, "Save") } },
            )
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        ) {
            OutlinedTextField(
                rule.name, { rule = rule.copy(name = it) }, label = { Text("Name") },
                singleLine = true, modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            )
            SwitchRow("Enabled", null, rule.enabled) { rule = rule.copy(enabled = it) }

            SectionTitle("When a notification comes from")
            AppChips(rule.apps, "Any app") { rule = rule.copy(apps = it) }

            SectionTitle("and is from")
            ContactChips(rule.contacts, "Anyone") { rule = rule.copy(contacts = it) }
            if (rule.contacts.isNotEmpty()) {
                Hint(
                    "Only notifications from one of these fire: a call, a chat or an SMS that shows the " +
                        "contact's name or the number in its title (a call: also in its text), or that names the " +
                        "contact itself (the phone app does). Picking a contact again adds another of its numbers."
                )
                if (rule.contacts.any { it.isNumberOnly }) {
                    Hint(
                        "A number or area code fits only where the notification shows a number: callers and " +
                            "senders not saved in your contacts. A saved contact mostly shows up by name – pick it. " +
                            "Android 15+ may hide an unknown caller's number from apps like this one; the log then " +
                            "shows “Sensitive notification content hidden”."
                    )
                }
                Hint(
                    "Calls: a ringing call fires once, however often the phone app updates it. Answering stops the " +
                        "alarm it started (with phone apps that report it, like Google's Phone). A call nobody " +
                        "answers fires once more as a missed call – a cooldown of about 120 seconds makes that one alarm. " +
                        "The log shows what each call notification carried and what every rule made of it."
                )
                if (rule.skipOngoing) {
                    Hint("Incoming calls are ongoing notifications: with “Skip ongoing” on (below), calls never fire this rule.",
                        error = true)
                }
            }

            SectionTitle("and it contains")
            Segmented(
                listOf("Anywhere", "Title", "Text"),
                MatchField.entries.indexOf(rule.field),
            ) { rule = rule.copy(field = MatchField.entries[it]) }
            Spacer(Modifier.height(8.dp))
            Segmented(
                listOf("Any word", "All words", "Regex"),
                MatchMode.entries.indexOf(rule.mode),
            ) { rule = rule.copy(mode = MatchMode.entries[it]) }
            val words = lines(keywordsText)
            val notification = if (rule.skipOngoing) "non-ongoing notification" else "notification"
            val badPattern = if (rule.mode == MatchMode.REGEX) words.firstOrNull { Matcher.pattern(rule, it) == null } else null
            OutlinedTextField(
                keywordsText, { keywordsText = it },
                label = { Text(if (rule.mode == MatchMode.REGEX) "Patterns, one per line" else "Words or phrases, one per line") },
                isError = badPattern != null,
                supportingText = {
                    val about = when {
                        badPattern != null -> "Not a valid pattern: $badPattern"
                        words.isEmpty() && rule.contacts.isNotEmpty() ->
                            "Empty: every $notification from the chosen contacts fires this rule."
                        words.isEmpty() && rule.apps.isEmpty() -> "Empty and no app chosen: EVERY $notification fires this rule."
                        words.isEmpty() -> "Empty: every $notification from the chosen apps fires this rule."
                        else -> "Title and text are searched; for chats, only the newest message."
                    }
                    Text(listOfNotNull(about, Matcher.anchorNote(rule)).joinToString("\n"))
                },
                minLines = 2, modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            )
            CheckRow("Case sensitive", rule.caseSensitive) { rule = rule.copy(caseSensitive = it) }
            // in every mode: it holds for the “But not” words below also when the words above are patterns
            CheckRow(Matcher.wholeWordLabel(rule.mode), rule.wholeWord) { rule = rule.copy(wholeWord = it) }
            OutlinedTextField(
                excludesText, { excludesText = it },
                label = { Text("But not if it contains (optional)") },
                minLines = 1, modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            )
            CheckRow("Skip ongoing notifications (music players, navigation, timers)", rule.skipOngoing) {
                rule = rule.copy(skipOngoing = it)
            }
            OutlinedTextField(
                cooldownText, { cooldownText = it.filter(Char::isDigit).take(6) },
                label = { Text("Cooldown in seconds (optional)") },
                supportingText = { Text("Don't fire again within this time. Empty = every matching notification fires.") },
                singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            )

            SectionTitle("Then")
            rule.actions.forEachIndexed { i, action ->
                // keyed on the count too: after a removal every card starts fresh instead of
                // inheriting the typed-in state of the card that used to sit at its index
                key(i, rule.actions.size) {
                    ActionCard(
                        action, rule,
                        onChange = { updateAction(i) { _ -> it } },
                        onRemove = { rule = rule.copy(actions = rule.actions.filterIndexed { j, _ -> j != i }) },
                    )
                }
                Spacer(Modifier.height(12.dp))
            }
            if (rule.actions.isEmpty()) Text("No actions – this rule would only show up in the log.")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { rule = rule.copy(actions = rule.actions + RuleAction.Alarm()) }) { Text("+ Alarm") }
                OutlinedButton(onClick = { rule = rule.copy(actions = rule.actions + RuleAction.Webhook()) }) { Text("+ Webhook") }
            }

            Spacer(Modifier.height(24.dp))
            OutlinedButton(
                onClick = {
                    val r = current()
                    RuleEngine.fire(context, r, sample(context, r), test = true)
                    context.toast("Fired “${r.label}” – see the log for results")
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Test this rule now") }
            if (!isNew) {
                TextButton(
                    onClick = { confirmDelete = true },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Delete rule") }
            }
            Spacer(Modifier.height(32.dp))
        }
    }

    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text("Save changes?") },
            confirmButton = { TextButton(onClick = { confirmDiscard = false; save() }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { confirmDiscard = false; onClose() }) { Text("Discard") } },
        )
    }
    if (confirmInClear.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = { confirmInClear = emptyList() },
            title = { Text("Send it unencrypted?") },
            text = {
                Text(
                    "This rule's webhook sends ${listing(confirmInClear)} over http://, unencrypted. Anyone between " +
                        "this phone and the server – a public Wi-Fi, a router on the way – can read it and use it " +
                        "themselves. Use https:// if the server offers it."
                )
            },
            confirmButton = { TextButton(onClick = { confirmInClear = emptyList(); save(anyway = true) }) { Text("Save anyway") } },
            dismissButton = { TextButton(onClick = { confirmInClear = emptyList() }) { Text("Back") } },
        )
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete “${rule.label}”?") },
            confirmButton = {
                TextButton(onClick = { Store.deleteRule(rule.id); onClose() }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }
}

@Composable
fun Segmented(options: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        options.forEachIndexed { i, label ->
            SegmentedButton(
                selected = i == selected,
                onClick = { onSelect(i) },
                shape = SegmentedButtonDefaults.itemShape(i, options.size),
            ) { Text(label, maxLines = 1) }
        }
    }
}

@Composable
private fun CheckRow(text: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!checked) }, verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, onChange)
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun ActionCard(action: RuleAction, rule: Rule, onChange: (RuleAction) -> Unit, onRemove: () -> Unit) {
    Card {
        Column(Modifier.padding(start = 16.dp, end = 8.dp, bottom = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    when (action) {
                        is RuleAction.Alarm -> "Ring an alarm"
                        is RuleAction.Webhook -> "Call a webhook"
                    },
                    style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onRemove) { Icon(Icons.Filled.Close, "Remove action") }
            }
            Column(Modifier.padding(end = 8.dp)) {
                when (action) {
                    is RuleAction.Alarm -> AlarmFields(action, onChange)
                    is RuleAction.Webhook -> WebhookFields(action, rule, onChange)
                }
            }
        }
    }
}

private fun soundName(context: Context, uri: String): String =
    if (uri.isBlank()) "Default alarm sound"
    else runCatching { RingtoneManager.getRingtone(context, Uri.parse(uri))?.getTitle(context) }.getOrNull() ?: "Custom sound"

@Composable
private fun AlarmFields(a: RuleAction.Alarm, onChange: (RuleAction) -> Unit) {
    val context = LocalContext.current
    var minutes by remember { mutableStateOf(a.autoStopMin.toString()) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        if (res.resultCode == Activity.RESULT_OK) {
            val uri = res.data?.let { IntentCompat.getParcelableExtra(it, RingtoneManager.EXTRA_RINGTONE_PICKED_URI, Uri::class.java) }
            val value = uri?.takeIf { it != Settings.System.DEFAULT_ALARM_ALERT_URI }?.toString().orEmpty()
            onChange(a.copy(soundUri = value))
        }
    }
    val previewing by SoundPreview.playing.collectAsState()
    // leaving the editor (or removing this action) must not leave a preview ringing
    DisposableEffect(Unit) { onDispose { SoundPreview.stop() } }
    Row(
        Modifier.fillMaxWidth().clickable {
            SoundPreview.stop()
            picker.launch(
                Intent(RingtoneManager.ACTION_RINGTONE_PICKER)
                    .putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_ALARM)
                    .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
                    .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, false)
                    .putExtra(RingtoneManager.EXTRA_RINGTONE_DEFAULT_URI, Settings.System.DEFAULT_ALARM_ALERT_URI)
                    .putExtra(
                        RingtoneManager.EXTRA_RINGTONE_EXISTING_URI,
                        a.soundUri.takeIf { it.isNotBlank() }?.let(Uri::parse) ?: Settings.System.DEFAULT_ALARM_ALERT_URI,
                    )
            )
        }.padding(vertical = 8.dp),
    ) {
        Column {
            Text("Sound", style = MaterialTheme.typography.bodyLarge)
            Text(soundName(context, a.soundUri), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        }
    }
    SwitchRow(
        "Own volume",
        if (a.useSystemVolume) "Off – rings at the phone's alarm volume"
        else "Rings at this volume, whatever the phone's alarm volume is set to",
        !a.useSystemVolume,
    ) { own ->
        SoundPreview.stop()
        onChange(a.copy(useSystemVolume = !own))
    }
    if (!a.useSystemVolume) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Slider(
                value = a.volume.toFloat(),
                onValueChange = { v ->
                    val next = a.copy(volume = v.roundToInt().coerceIn(1, 100))
                    onChange(next)
                    SoundPreview.update(next)
                },
                valueRange = 1f..100f,
                modifier = Modifier.weight(1f),
            )
            Text("${a.volume} %", style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.End,
                modifier = Modifier.width(64.dp))
        }
    }
    TextButton(onClick = { if (previewing) SoundPreview.stop() else SoundPreview.play(context, a) }) {
        Text(if (previewing) "Stop preview" else "Preview sound")
    }
    SwitchRow("Vibrate", null, a.vibrate) { onChange(a.copy(vibrate = it)) }
    OutlinedTextField(
        minutes,
        {
            minutes = it.filter(Char::isDigit).take(4)
            onChange(a.copy(autoStopMin = minutes.toIntOrNull() ?: 0))
        },
        label = { Text("Stop by itself after (minutes)") },
        supportingText = { Text("0 = ring until you stop it") },
        singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun WebhookFields(a: RuleAction.Webhook, rule: Rule, onChange: (RuleAction) -> Unit) {
    val context = LocalContext.current
    OutlinedTextField(
        a.url, { onChange(a.copy(url = it.trim())) }, label = { Text("URL") },
        placeholder = { Text("https://ntfy.sh/my-topic") },
        singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        modifier = Modifier.fillMaxWidth(),
    )
    val clear = Credentials.inClear(a)
    if (clear.isNotEmpty()) {
        Hint(
            "Unencrypted: ${listing(clear)} would go over http://. Anyone between this phone and the server " +
                "(a public Wi-Fi, a router on the way) can read it. Use https:// if the server offers it.",
            error = true,
        )
    }
    val missing = Credentials.missing(a)
    if (missing) {
        Hint(
            "A password or token did not come along: backups and exports leave them out. Replace each " +
                "{secret:…} with it – until then this webhook is not sent.",
            error = true,
        )
    }
    Spacer(Modifier.height(8.dp))
    Segmented(Webhook.METHODS, Webhook.METHODS.indexOf(a.method).coerceAtLeast(0)) { onChange(a.copy(method = Webhook.METHODS[it])) }
    OutlinedTextField(
        a.headers, { onChange(a.copy(headers = it)) }, label = { Text("Headers (optional)") },
        placeholder = { Text("Authorization: Bearer …") },
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
    )
    if (a.method != "GET") {
        OutlinedTextField(
            a.body, { onChange(a.copy(body = it)) }, label = { Text("Body") },
            minLines = 3, modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        )
    }
    Text(
        "Placeholders: ${Webhook.PLACEHOLDERS}",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 4.dp),
    )
    TextButton(
        enabled = a.url.startsWith("http") && !missing,
        onClick = {
            Webhook.test(a, rule.label, sample(context, rule)) {
                context.toast("Webhook: $it")
            }
        },
    ) { Text("Send test") }
}
