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
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Icon
import androidx.compose.material3.InputChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.niklasvelo.wakeonnoti.data.RuleContact
import io.github.niklasvelo.wakeonnoti.engine.ContactMatch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Picked contacts as removable chips, plus a chip that opens the phone's own contact picker.
 * No contacts permission: the picker hands over the one entry picked, readable until this
 * screen closes, and the rule keeps what it read then.
 */
@Composable
fun ContactChips(contacts: List<RuleContact>, emptyLabel: String, onChange: (List<RuleContact>) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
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
                leadingIcon = { Icon(Icons.Filled.Person, null, Modifier.size(18.dp)) },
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
    }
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
