@file:OptIn(ExperimentalLayoutApi::class)

package io.github.niklasvelo.wakeonnoti.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Phone
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Icon
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.niklasvelo.wakeonnoti.data.RuleContact
import io.github.niklasvelo.wakeonnoti.data.isNumberPrefix
import io.github.niklasvelo.wakeonnoti.engine.ContactMatch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Picked contacts and typed numbers as removable chips, plus a chip that opens the phone's own
 * contact picker and one to type a number or prefix. No contacts permission: the picker hands over
 * the one entry picked, readable until this screen closes, and the rule keeps what it read then.
 */
@Composable
fun ContactChips(contacts: List<RuleContact>, emptyLabel: String, onChange: (List<RuleContact>) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var typing by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val uri = res.data?.data
        if (res.resultCode != Activity.RESULT_OK || uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val picked = withContext(Dispatchers.IO) { ContactPicker.read(context, uri) }
            if (picked == null) context.toast("Could not read that contact")
            else onChange(ContactMatch.add(contacts, picked))
        }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (contacts.isEmpty()) {
            Text(emptyLabel, Modifier.align(Alignment.CenterVertically).padding(end = 4.dp))
        }
        contacts.forEach { c ->
            InputChip(
                selected = false,
                onClick = { onChange(contacts - c) },
                label = {
                    val more = if (c.numbers.size > 1) " (${c.numbers.size} numbers)" else ""
                    Text(c.label + more, maxLines = 1, overflow = TextOverflow.Ellipsis)
                },
                leadingIcon = {
                    Icon(if (c.isNumberOnly) Icons.Filled.Phone else Icons.Filled.Person, null, Modifier.size(18.dp))
                },
                trailingIcon = { Icon(Icons.Filled.Close, "Remove", Modifier.size(16.dp)) },
            )
        }
        AssistChip(
            onClick = {
                val launched = ContactPicker.intents().any { intent ->
                    try {
                        picker.launch(intent)
                        true
                    } catch (_: ActivityNotFoundException) {
                        false
                    }
                }
                if (!launched) context.toast("No contacts app on this phone to pick from")
            },
            label = { Text(if (contacts.isEmpty()) "Choose contact" else "+ Contact") },
        )
        AssistChip(onClick = { typing = true }, label = { Text("+ Number") })
    }
    if (typing) {
        NumberDialog(onDismiss = { typing = false }) { number, prefix ->
            typing = false
            onChange(ContactMatch.addNumber(contacts, number, prefix))
        }
    }
}

/** A number typed in: a whole one, or the start every number must have (area code, country code). */
@Composable
private fun NumberDialog(onDismiss: () -> Unit, onAdd: (String, Boolean) -> Unit) {
    var number by remember { mutableStateOf("") }
    var prefix by remember { mutableStateOf(false) }
    val digits = number.count { it in '0'..'9' }
    val valid = if (prefix) ContactMatch.validPrefix(number) else digits >= 3
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Number or area code") },
        text = {
            Column {
                OutlinedTextField(
                    number, { v -> number = v.filter { it.isDigit() || it in " +-()/.*" }.take(30) },
                    singleLine = true, modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text(if (prefix) "+49 30" else "+49 171 1234567") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                )
                listOf(false to "Exactly this number", true to "Every number starting with it").forEach { (p, label) ->
                    Row(
                        Modifier.fillMaxWidth().selectable(selected = prefix == p, onClick = { prefix = p }),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = prefix == p, onClick = { prefix = p })
                        Text(label, style = MaterialTheme.typography.bodyMedium)
                    }
                }
                Text(
                    "Spaces, dashes, brackets, +49, 0049 and a leading 0 do not matter: “+49 30” fits " +
                        "030 1234567 and +49 30 1234567. It fits a number the notification shows – a caller or " +
                        "sender not saved in your contacts. For a saved contact, phones mostly show only the " +
                        "name: pick the contact for those.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        },
        confirmButton = {
            TextButton(enabled = valid, onClick = { onAdd(number, prefix || isNumberPrefix(number)) }) { Text("Add") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

object ContactPicker {
    private const val TAG = "ContactPicker"

    /**
     * A phone number first: it brings the number along with the name and the contact's key.
     * The plain contact list is the fallback for a phone without a number picker.
     */
    fun intents() = listOf(
        Intent(Intent.ACTION_PICK, Phone.CONTENT_URI),
        Intent(Intent.ACTION_PICK, ContactsContract.Contacts.CONTENT_URI),
    )

    /** What the picker granted: a phone number row, or (fallback) a contact. Null if unreadable. */
    fun read(context: Context, uri: Uri): RuleContact? =
        query(context, uri, arrayOf(Phone.DISPLAY_NAME, Phone.DISPLAY_NAME_ALTERNATIVE, Phone.LOOKUP_KEY, Phone.NUMBER))
            ?: query(context, uri, arrayOf(
                ContactsContract.Contacts.DISPLAY_NAME, ContactsContract.Contacts.DISPLAY_NAME_ALTERNATIVE,
                ContactsContract.Contacts.LOOKUP_KEY,
            ))

    private fun query(context: Context, uri: Uri, columns: Array<String>): RuleContact? = try {
        context.contentResolver.query(uri, columns, null, null, null)?.use { c ->
            if (!c.moveToFirst()) return@use null
            fun col(i: Int) = if (c.isNull(i)) "" else c.getString(i).orEmpty().trim()
            val name = col(0)
            RuleContact(
                name = name,
                altName = col(1).takeIf { it != name }.orEmpty(),
                lookupKey = col(2),
                numbers = if (columns.size > 3) listOf(col(3)).filter { it.isNotEmpty() } else emptyList(),
            ).takeIf { it.name.isNotEmpty() || it.numbers.isNotEmpty() }
        }
    } catch (e: Exception) {  // a column this URI does not have, or no permission after all
        Log.w(TAG, "cannot read $uri with ${columns.toList()}", e)
        null
    }
}
