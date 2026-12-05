@file:OptIn(ExperimentalLayoutApi::class)

package io.github.niklasvelo.wakeonnoti.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.os.Build
import android.text.format.DateFormat
import android.text.format.DateUtils
import android.util.LruCache
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import io.github.niklasvelo.wakeonnoti.BuildConfig
import io.github.niklasvelo.wakeonnoti.data.EventLog
import io.github.niklasvelo.wakeonnoti.data.Store
import io.github.niklasvelo.wakeonnoti.engine.label
import io.github.niklasvelo.wakeonnoti.system.Apps
import io.github.niklasvelo.wakeonnoti.system.DndCheck
import io.github.niklasvelo.wakeonnoti.system.Health
import io.github.niklasvelo.wakeonnoti.system.KeepAliveService
import io.github.niklasvelo.wakeonnoti.system.KeepAliveStart
import io.github.niklasvelo.wakeonnoti.system.ListenerDoctor
import io.github.niklasvelo.wakeonnoti.system.Notifications
import io.github.niklasvelo.wakeonnoti.update.Updater
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.Date

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
        modifier = modifier.padding(top = 20.dp, bottom = 8.dp),
    )
}

@Composable
fun SwitchRow(title: String, detail: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (detail != null) {
                Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked, onChange)
    }
}

// ------------------------------------------------------------------ status --

private class Check(val ok: Boolean, val title: String, val detail: String, val fix: String, val action: () -> Unit)

@Composable
private fun rememberChecks(): List<Check> {
    val context = LocalContext.current
    val tick by Health.tick.collectAsState()
    val doctor by ListenerDoctor.status.collectAsState()
    val notifPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { Health.tick.value++ }
    // Do Not Disturb is switched from the quick settings, over the app: no resume, only the focus comes back
    val focused = LocalWindowInfo.current.isWindowFocused
    val config by Store.config.collectAsState()
    val keepAliveOn = config.settings.keepAlive
    val keepAlive by KeepAliveService.starts.state.collectAsState()

    return remember(tick, doctor.state, doctor.repairing, doctor.lastRepair, focused, keepAliveOn, keepAlive) {
        val access = Health.hasAccess(context)
        val dnd = Health.doNotDisturb(context)
        // only while it is switched on; Start from here, in front of the user, is allowed to
        val keepAliveCheck = KeepAliveStart.row(
            keepAliveOn, keepAlive, KeepAliveService.isForeground(context),
        ) { time(context, it) }?.let { Check(it.ok, it.title, it.detail, "Start") { KeepAliveService.sync(context) } }
        listOfNotNull(
            Check(access, "Notification access",
                "Off – WakeOnNoti sees nothing until you allow it. Toggle greyed out? Open App info → ⋮ → Allow restricted settings, then try again.",
                "Allow") { context.open(Health.accessSettings(context)) },
            // CHECKING is not a problem: Android binds the listener a moment after the process starts
            Check(doctor.state != ListenerDoctor.State.DISCONNECTED, "Listener connection",
                listenerProblem(context, doctor),
                if (doctor.repairing) "Repairing…" else "Repair") { ListenerDoctor.repairNow() },
            keepAliveCheck,
            Check(Health.canNotify(context), "Notification permission",
                "Off – needed to show the alarm and its Stop button.", "Allow") {
                if (Build.VERSION.SDK_INT >= 33) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                else context.open(Health.notificationSettings(context))
            },
            Check(Health.ignoresBatteryOptimizations(context), "Battery optimization",
                "On – Android may put WakeOnNoti to sleep and stop the listener. Choose “Allow” / “Unrestricted”.",
                "Fix") { context.open(Health.batterySettings(context)) },
            Check(Health.canFullScreen(context), "Full-screen alarms",
                "Not allowed – the alarm cannot show over the lock screen (it still rings).",
                "Allow") { context.open(Health.fullScreenSettings(context)) },
            Check(dnd == DndCheck.Result.OK, "Do Not Disturb", doNotDisturbProblem(dnd),
                if (dnd == DndCheck.Result.NO_ACCESS) "Allow" else "Fix") {
                // there is no access to give by itself: notification access brings it (DndCheck)
                context.open(
                    if (dnd == DndCheck.Result.NO_ACCESS) Health.accessSettings(context) else Health.doNotDisturbSettings(),
                )
            },
            Check(!Health.backgroundRestricted(context), "Background activity",
                "Restricted – Android stops WakeOnNoti in the background. App info → Battery → “Unrestricted”.",
                "Fix") { context.open(Health.appDetails(context)) },
            // shows only while it can really apply: with notification access Android exempts us itself
            Check(!Health.hibernationRestricted(context), "Pausing unused apps",
                "On – Android may pause an app that is rarely opened. Allowing notification access (above) " +
                    "exempts WakeOnNoti by itself; or switch it off in App info (“Pause app activity if unused”, " +
                    "on newer Android “Manage app if unused”).",
                "Fix") { context.open(Health.hibernationSettings(context)) },
        )
    }
}

private fun time(c: Context, at: Long) = DateFormat.getTimeFormat(c).format(Date(at))

private fun listenerProblem(c: Context, s: ListenerDoctor.Status) = buildString {
    append("Android is not delivering notifications to WakeOnNoti (since ${time(c, s.since)}).")
    s.lastRepair?.let { append(" Last repair: $it.") }
    append(" If Repair does not bring it back, turn notification access for WakeOnNoti off and on again")
    append(if (Health.isSamsung) ", and add it to Samsung's Never sleeping apps (below)." else ".")
}

private fun doNotDisturbProblem(dnd: DndCheck.Result) = when (dnd) {
    DndCheck.Result.OK -> ""
    DndCheck.Result.TOTAL_SILENCE ->
        "On, total silence – an alarm would make no sound and not vibrate. Turn Do Not Disturb off, " +
            "or change the schedule, mode or app that switched it on."
    DndCheck.Result.BLOCKING ->
        "On without alarms – an alarm would make no sound and not vibrate. Allow “Alarms” in Do Not Disturb " +
            "(or in the schedule or mode that is on), or turn it off."
    DndCheck.Result.SET_TO_BLOCK ->
        "Set to block alarms – while Do Not Disturb is on, an alarm would make no sound and not vibrate. " +
            "Allow “Alarms” in its settings."
    DndCheck.Result.NO_ACCESS ->
        "No access – WakeOnNoti cannot tell whether Do Not Disturb would mute the alarm, nor show its Stop " +
            "screen over it. Allowing notification access (above) includes this."
}

/** One line on what the listener is doing - the answer to "is it actually listening?". */
@Composable
private fun ListenerStatusText(s: ListenerDoctor.Status, modifier: Modifier = Modifier) {
    val c = LocalContext.current
    val last = Health.lastNotificationAt
    val lastText = if (last == 0L) "never" else DateUtils.getRelativeTimeSpanString(last).toString()
    val text = when (s.state) {
        ListenerDoctor.State.CONNECTED -> "Listening since ${time(c, s.since)} · last notification $lastText"
        ListenerDoctor.State.CHECKING -> "Checking the notification listener…"
        ListenerDoctor.State.DISCONNECTED ->
            "Not receiving notifications since ${time(c, s.since)}" + if (s.repairing) " – repairing…" else ""
        ListenerDoctor.State.NO_ACCESS -> "Notification access is off"
    } + if (s.checkedAt > 0) " · checked ${time(c, s.checkedAt)}" else ""
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier)
}

/**
 * What this phone's maker needs beyond the checks, if anything. Nothing tells an app whether it
 * is done (on One UI's Never-sleeping list, allowed to autostart), so this is advice, not a check.
 */
@Composable
private fun MakerTip(onError: Boolean) {
    val context = LocalContext.current
    when {
        // One UI puts apps to sleep that were not opened for a few days ("Put unused apps to
        // sleep"), and a sleeping app's listener is unbound
        Health.isSamsung -> Tip(
            "Samsung: keep WakeOnNoti awake",
            "Settings → Battery → Background usage limits → Never sleeping apps → add WakeOnNoti. " +
                "Otherwise One UI puts it to sleep after a few days without being opened, and the listener stops.",
            onError,
        ) { context.open(Health.samsungBatterySettings(context)) }
        // where the autostart switch is differs too much to open it: app info is the common start
        Health.isAutostartMaker -> Tip(
            "Keep WakeOnNoti awake on this phone",
            "Allow Autostart (or Auto-launch / App launch) and unrestricted battery use for WakeOnNoti, in " +
                "App info or the phone's security app, and check that notification access stays on. Names differ " +
                "by maker. Otherwise the phone may stop the listener.",
            onError,
        ) { context.open(Health.appDetails(context)) }
    }
}

@Composable
private fun Tip(title: String, detail: String, onError: Boolean, onOpen: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Filled.Info, null, modifier = Modifier.size(20.dp),
            tint = if (onError) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(detail, style = MaterialTheme.typography.bodySmall)
        }
        Spacer(Modifier.width(8.dp))
        OutlinedButton(onClick = onOpen) { Text("Open") }
    }
}

fun Context.open(intent: Intent) {
    runCatching { startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        .onFailure { runCatching { startActivity(Health.appDetails(this).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
}

/** Home: what is wrong, with a fix button each - or one quiet line saying it is listening. */
@Composable
fun ProblemsCard() {
    val doctor by ListenerDoctor.status.collectAsState()
    val problems = rememberChecks().filter { !it.ok }
    if (problems.isEmpty()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.CheckCircle, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(8.dp))
            ListenerStatusText(doctor)
        }
        return
    }
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
        Column(Modifier.padding(16.dp)) {
            Text("Alarms may not fire", style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onErrorContainer)
            problems.forEach { CheckRow(it, onError = true) }
            if (doctor.state == ListenerDoctor.State.DISCONNECTED) MakerTip(onError = true)
        }
    }
}

/** Settings: every check, ok or not. */
@Composable
fun StatusList() {
    val doctor by ListenerDoctor.status.collectAsState()
    rememberChecks().forEach { CheckRow(it, onError = false) }
    MakerTip(onError = false)
    ListenerStatusText(doctor, Modifier.padding(top = 8.dp))
    doctor.lastRepair?.let {
        Text("Last repair: $it", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun CheckRow(c: Check, onError: Boolean) {
    val tint = when {
        c.ok -> MaterialTheme.colorScheme.primary
        onError -> MaterialTheme.colorScheme.onErrorContainer
        else -> MaterialTheme.colorScheme.error
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(if (c.ok) Icons.Filled.CheckCircle else Icons.Filled.Warning, null, tint = tint, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(c.title, style = MaterialTheme.typography.bodyLarge)
            if (!c.ok) Text(c.detail, style = MaterialTheme.typography.bodySmall)
        }
        if (!c.ok) {
            Spacer(Modifier.width(8.dp))
            Button(onClick = c.action) { Text(c.fix) }
        }
    }
}

// -------------------------------------------------------------- rules lost --

private const val RULES_LOST = "Your rules could not be loaded"

private fun count(rules: Int) = if (rules == 1) "1 rule" else "$rules rules"

/**
 * Home: config.json could not be read (data/ConfigKeeper), so that an empty rule list does not pass
 * for a fresh install. Stays while there is something to restore, or until something is saved again.
 */
@Composable
fun RulesLostHint(onOpen: () -> Unit) {
    val unreadable by Store.unreadable.collectAsState()
    val before by Store.restorable.collectAsState()
    if (!unreadable && before == null) return
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Text(RULES_LOST, style = MaterialTheme.typography.titleMedium)
            Text(
                before?.let { "The last good state, with ${count(it.rules.size)}, can be restored in Settings." }
                    ?: "The settings file was unreadable, and there is no earlier state. Import a backup in Settings.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Spacer(Modifier.height(8.dp))
            Button(onClick = onOpen) { Text("Open Settings") }
        }
    }
}

/** Settings: the same, with the way back. */
@Composable
fun RulesLostCard() {
    val context = LocalContext.current
    val unreadable by Store.unreadable.collectAsState()
    val before by Store.restorable.collectAsState()
    val config by Store.config.collectAsState()
    var confirmRestore by remember { mutableStateOf(false) }
    var confirmDiscard by remember { mutableStateOf(false) }
    if (!unreadable && before == null) return
    Card(
        Modifier.fillMaxWidth().padding(top = 8.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(RULES_LOST, style = MaterialTheme.typography.titleMedium)
            val old = before
            Text(
                if (old == null) {
                    "The settings file was unreadable, and there is no earlier state to restore. " +
                        "If you exported your rules, import that file under Backup."
                } else {
                    "The settings file was unreadable. The last good state is still here, with ${count(old.rules.size)}: " +
                        old.rules.joinToString(", ") { it.label } + "."
                },
                style = MaterialTheme.typography.bodyMedium,
            )
            if (old != null) {
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { confirmRestore = true }) { Text("Restore") }
                    TextButton(onClick = { confirmDiscard = true }) { Text("Discard") }
                }
            }
        }
    }

    val old = before ?: return
    if (confirmRestore) {
        AlertDialog(
            onDismissRequest = { confirmRestore = false },
            title = { Text("Restore the last good state?") },
            text = {
                Text("This replaces your ${count(config.rules.size)} and all settings with the ${count(old.rules.size)} from before.")
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmRestore = false
                    if (Store.restore()) {
                        KeepAliveService.sync(context)
                        Notifications.cancelRulesUnreadable(context)
                        context.toast("Restored ${count(old.rules.size)}")
                    } else {
                        context.toast("Could not restore – is the phone's storage full?")
                    }
                }) { Text("Restore") }
            },
            dismissButton = { TextButton(onClick = { confirmRestore = false }) { Text("Cancel") } },
        )
    }
    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text("Discard the last good state?") },
            text = { Text("The ${count(old.rules.size)} from before are deleted for good.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDiscard = false
                    Store.discardRestorable()
                    Notifications.cancelRulesUnreadable(context)
                }) { Text("Discard") }
            },
            dismissButton = { TextButton(onClick = { confirmDiscard = false }) { Text("Cancel") } },
        )
    }
}

// ------------------------------------------------------- from a newer version --

private const val FROM_NEWER = "Settings from a newer WakeOnNoti"
private const val FROM_NEWER_TEXT =
    "The settings file was written by a newer version. It is left as it is: changes you make now are not " +
        "saved, and rules may behave differently."

/** Home: config.json is from a newer version (data/ConfigKeeper), so that nobody edits rules that will not be kept. */
@Composable
fun FromNewerHint(onOpen: () -> Unit) {
    val fromNewer by Store.fromNewer.collectAsState()
    if (!fromNewer) return
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Text(FROM_NEWER, style = MaterialTheme.typography.titleMedium)
            Text("$FROM_NEWER_TEXT Update WakeOnNoti.", style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(8.dp))
            Button(onClick = onOpen) { Text("Open Settings") }
        }
    }
}

/** Settings: the same, with the way out for who stays on this version. */
@Composable
fun FromNewerCard() {
    val context = LocalContext.current
    val fromNewer by Store.fromNewer.collectAsState()
    var confirm by remember { mutableStateOf(false) }
    if (!fromNewer) return
    Card(
        Modifier.fillMaxWidth().padding(top = 8.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(FROM_NEWER, style = MaterialTheme.typography.titleMedium)
            Text(
                "$FROM_NEWER_TEXT Update WakeOnNoti (below, under Updates) to get everything back. " +
                    "Export gives you the file as it is.",
                style = MaterialTheme.typography.bodyMedium,
            )
            TextButton(onClick = { confirm = true }) { Text("Stay on this version") }
        }
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Save in this version's format?") },
            text = {
                Text(
                    "The settings are saved as this version reads them, and changes are kept again. What only the " +
                        "newer version knows is left out, along with the webhook passwords and tokens only that used. " +
                        "A copy of the file stays inside the app, but WakeOnNoti cannot bring it back by itself – " +
                        "export first to keep one."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirm = false
                    if (Store.replace()) {
                        KeepAliveService.sync(context)
                        Notifications.cancelRulesUnreadable(context)
                    } else {
                        context.toast("Could not save – is the phone's storage full?")
                    }
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } },
        )
    }
}

// ----------------------------------------------------------------- updates --

@Composable
fun UpdatePanel() {
    val context = LocalContext.current
    val state by Updater.state.collectAsState()
    Text("Installed: ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.bodyMedium)
    Spacer(Modifier.height(8.dp))
    when (val s = state) {
        Updater.State.Idle -> OutlinedButton(onClick = { Updater.check() }) { Text("Check for updates") }
        Updater.State.Checking -> Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            Spacer(Modifier.width(12.dp))
            Text("Checking…")
        }
        Updater.State.UpToDate -> {
            Text("You have the newest version.")
            TextButton(onClick = { Updater.check() }) { Text("Check again") }
        }
        is Updater.State.Available -> UpdateAvailable(s.release) { Updater.install(context) }
        is Updater.State.Downloading -> {
            Text("Downloading ${s.release.version}… ${s.percent}%")
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(progress = { s.percent / 100f }, modifier = Modifier.fillMaxWidth())
        }
        is Updater.State.Installing -> if (s.asked) {
            Text("Confirm Android's install prompt to finish updating to ${s.release.version}.")
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = { Updater.showPrompt(context) }) { Text("Show the install prompt") }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(12.dp))
                Text("Installing ${s.release.version}… WakeOnNoti closes when it is done.")
            }
        }
        is Updater.State.Failed -> {
            Text(s.message, color = MaterialTheme.colorScheme.error)
            Spacer(Modifier.height(8.dp))
            if (s.release != null) Button(onClick = { Updater.install(context) }) { Text("Retry update") }
            else OutlinedButton(onClick = { Updater.check() }) { Text("Check again") }
        }
    }
}

@Composable
private fun UpdateAvailable(release: Updater.Release, onInstall: () -> Unit) {
    val context = LocalContext.current
    Text("Version ${release.version} is available", style = MaterialTheme.typography.titleMedium)
    if (release.notes.isNotBlank()) Text(release.notes, style = MaterialTheme.typography.bodyMedium)
    Spacer(Modifier.height(8.dp))
    Button(onClick = onInstall) { Text("Install update") }
    Text(
        if (Health.canInstall(context)) "Your rules and settings are kept."
        else "The first time, Android asks you to allow installs from WakeOnNoti – allow it, come back and tap again. Your rules and settings are kept.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** Home: a compact banner while an update waits. */
@Composable
fun UpdateBanner(onOpen: () -> Unit) {
    val state by Updater.state.collectAsState()
    val release = (state as? Updater.State.Available)?.release ?: return
    Card(onClick = onOpen, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Update available: ${release.version}", style = MaterialTheme.typography.titleMedium)
                Text("Rules and settings are kept", style = MaterialTheme.typography.bodySmall)
            }
            val context = LocalContext.current
            Button(onClick = { Updater.install(context) }) { Text("Install") }
        }
    }
}

// -------------------------------------------------------------------- apps --

private val iconCache = LruCache<String, ImageBitmap>(200)

@Composable
fun AppIcon(pkg: String, size: Dp) {
    val context = LocalContext.current
    var icon by remember(pkg) { mutableStateOf(iconCache.get(pkg)) }
    LaunchedEffect(pkg) {
        if (icon == null) {
            icon = withContext(Dispatchers.IO) {
                Apps.icon(context, pkg)?.toBitmap(96, 96)?.asImageBitmap()?.also { iconCache.put(pkg, it) }
            }
        }
    }
    icon?.let { Image(it, null, Modifier.size(size)) } ?: Spacer(Modifier.size(size))
}

/** Chosen apps as removable chips, plus a chip that opens the picker. */
@Composable
fun AppChips(pkgs: List<String>, emptyLabel: String, onChange: (List<String>) -> Unit) {
    val context = LocalContext.current
    var picking by remember { mutableStateOf(false) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (pkgs.isEmpty()) {
            Text(emptyLabel, Modifier.align(Alignment.CenterVertically).padding(end = 4.dp))
        }
        pkgs.forEach { pkg ->
            InputChip(
                selected = false,
                onClick = { onChange(pkgs - pkg) },
                label = { Text(Apps.label(context, pkg), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                leadingIcon = { AppIcon(pkg, 18.dp) },
                trailingIcon = { Icon(Icons.Filled.Close, "Remove", Modifier.size(16.dp)) },
            )
        }
        AssistChip(onClick = { picking = true }, label = { Text(if (pkgs.isEmpty()) "Choose apps" else "Change") })
    }
    if (picking) {
        AppPickerDialog(pkgs.toSet(), onDismiss = { picking = false }) {
            picking = false
            onChange(it)
        }
    }
}

@Composable
fun AppPickerDialog(initial: Set<String>, onDismiss: () -> Unit, onDone: (List<String>) -> Unit) {
    val context = LocalContext.current
    var selected by remember { mutableStateOf(initial) }
    var query by remember { mutableStateOf("") }
    val apps by produceState<List<Apps.AppInfo>?>(null) {
        // apps that sent notifications show up even when they have no launcher icon
        val seen = EventLog.entries.value.map { it.pkg }.filter { it.isNotBlank() }
        value = withContext(Dispatchers.IO) { Apps.list(context, seen + initial) }
    }
    fun toggle(pkg: String) { selected = if (pkg in selected) selected - pkg else selected + pkg }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Choose apps") },
        text = {
            Column {
                OutlinedTextField(
                    query, { query = it.trim() }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("Search, or type a package name") },
                )
                Spacer(Modifier.height(8.dp))
                val list = apps
                if (list == null) {
                    CircularProgressIndicator(Modifier.padding(16.dp))
                } else {
                    val shown = list.filter {
                        query.isBlank() || it.label.contains(query, true) || it.pkg.contains(query, true)
                    }.sortedByDescending { it.pkg in initial }
                    LazyColumn(Modifier.heightIn(max = 360.dp)) {
                        if (query.contains('.') && list.none { it.pkg == query }) {
                            item {
                                TextButton(onClick = { toggle(query) }) {
                                    Text(if (query in selected) "Remove package $query" else "Add package $query")
                                }
                            }
                        }
                        items(shown, key = { it.pkg }) { app ->
                            Row(
                                Modifier.fillMaxWidth().clickable { toggle(app.pkg) }.padding(vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                AppIcon(app.pkg, 32.dp)
                                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                                    Text(app.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(app.pkg, style = MaterialTheme.typography.bodySmall, maxLines = 1,
                                        overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Checkbox(app.pkg in selected, onCheckedChange = { toggle(app.pkg) })
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onDone(selected.toList()) }) { Text("Done (${selected.size})") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
