@file:OptIn(ExperimentalMaterial3Api::class)

package io.github.niklasvelo.wakeonnoti.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.niklasvelo.wakeonnoti.BuildConfig
import io.github.niklasvelo.wakeonnoti.data.Config
import io.github.niklasvelo.wakeonnoti.data.Credentials
import io.github.niklasvelo.wakeonnoti.data.Store
import io.github.niklasvelo.wakeonnoti.engine.label
import io.github.niklasvelo.wakeonnoti.system.Health
import io.github.niklasvelo.wakeonnoti.system.ListenerDoctor
import io.github.niklasvelo.wakeonnoti.system.KeepAliveService
import io.github.niklasvelo.wakeonnoti.system.Notifications
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun SettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val config by Store.config.collectAsState()
    val s = config.settings
    val fromNewer by Store.fromNewer.collectAsState()
    var pendingImport by remember { mutableStateOf<PendingImport?>(null) }

    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching {
            val export = Store.exportJson() ?: error("the newer version's file cannot be exported, update WakeOnNoti first")
            context.contentResolver.openOutputStream(uri)!!.use { it.write(export.toByteArray()) }
        }.fold(
            { context.toast(if (fromNewer) "Exported the settings file as it is" else "Exported ${config.rules.size} rules") },
            { context.toast("Export failed: ${it.message}") },
        )
    }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        var newer = false
        runCatching {
            val text = context.contentResolver.openInputStream(uri)!!.use { it.readBytes().toString(Charsets.UTF_8) }
            val json = JSONObject(text)
            newer = Config.isNewer(json)
            PendingImport(text, Config.fromJson(json), newer)
        }.fold({ pendingImport = it }, {
            context.toast(
                if (newer) "From a newer WakeOnNoti – update first to import it" else "Not a WakeOnNoti settings file"
            )
        })
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        ) {
            RulesLostCard()
            FromNewerCard()

            SectionTitle("Status")
            StatusList()

            SectionTitle("Reliability")
            SwitchRow(
                "Keep-alive service",
                "A silent, permanent notification that stops Android from killing WakeOnNoti in the background. " +
                    "Turn it on if alarms sometimes don't fire.",
                s.keepAlive,
            ) { on ->
                Store.updateSettings { it.copy(keepAlive = on) }
                KeepAliveService.sync(context)
            }
            SwitchRow(
                "Log incoming notifications",
                "Lists every notification in the log (only on this phone) – handy for writing rules.",
                s.logNotifications,
            ) { on -> Store.updateSettings { it.copy(logNotifications = on) } }
            OutlinedButton(onClick = {
                ListenerDoctor.repairNow()
                context.toast("Checking the notification listener…")
            }) { Text("Repair notification listener") }

            SectionTitle("Backup")
            Text(
                "Rules and settings survive in-app updates. Export a copy before reinstalling or moving to a new phone. " +
                    "Webhook passwords and tokens are left out, here and in Android's backup: this phone fills them " +
                    "back in on import, another one asks for them again. The file still holds the rest of your " +
                    "webhooks and the contacts in your rules – keep it private.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    exporter.launch("wakeonnoti-${SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())}.json")
                }) { Text("Export") }
                OutlinedButton(onClick = { importer.launch(arrayOf("application/json", "application/octet-stream", "text/*")) }) {
                    Text("Import")
                }
            }

            SectionTitle("Updates")
            UpdatePanel()

            SectionTitle("About")
            Text(
                "WakeOnNoti ${BuildConfig.VERSION_NAME} – open source. Everything stays on this phone unless a rule's " +
                    "webhook sends it somewhere.",
                style = MaterialTheme.typography.bodyMedium,
            )
            TextButton(onClick = { context.open(Intent(Intent.ACTION_VIEW, Uri.parse(BuildConfig.REPO_URL))) }) {
                Text("Source code on GitHub")
            }
            Spacer(Modifier.height(32.dp))
        }
    }

    pendingImport?.let { (text, imported, newer) ->
        AlertDialog(
            onDismissRequest = { pendingImport = null },
            title = { Text("Import settings?") },
            text = {
                Text(
                    listOfNotNull(
                        "This replaces your ${config.rules.size} rules and all settings with the " +
                            "${imported.rules.size} rules from the file.",
                        "The file is from a newer WakeOnNoti: what this version does not know is left out, so rules " +
                            "may behave differently. Update first to keep everything.".takeIf { newer },
                        ("Your current settings file is from a newer WakeOnNoti too: importing writes over it. " +
                            "A copy stays inside the app.").takeIf { fromNewer },
                    ).joinToString("\n\n")
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val done = Store.importJson(text)
                    KeepAliveService.sync(context)
                    Notifications.cancelRulesUnreadable(context)
                    pendingImport = null
                    val missing = done.rules.filter { Credentials.missing(it) }
                    context.toast(
                        // still from a newer version: that file could not be replaced
                        if (Store.fromNewer.value) "Could not save – is the phone's storage full?"
                        else "Imported ${done.rules.size} rules" +
                            if (missing.isEmpty()) "" else ". Enter the webhook passwords and tokens again in: " +
                                missing.joinToString(", ") { "“${it.label}”" }
                    )
                }) { Text("Replace") }
            },
            dismissButton = { TextButton(onClick = { pendingImport = null }) { Text("Cancel") } },
        )
    }
}

/** A file chosen to import, read and waiting for the user's yes; [newer]: it is from a newer version. */
private data class PendingImport(val text: String, val config: Config, val newer: Boolean)
