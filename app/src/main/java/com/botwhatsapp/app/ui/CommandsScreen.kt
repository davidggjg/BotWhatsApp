package com.botwhatsapp.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.botwhatsapp.app.BotApp
import com.botwhatsapp.app.data.ActionType
import com.botwhatsapp.app.data.Command
import com.botwhatsapp.app.data.Delivery
import com.botwhatsapp.app.data.MatchType
import com.botwhatsapp.app.data.Scope
import com.botwhatsapp.app.data.deliversPrivately

@Composable
fun CommandsScreen(modifier: Modifier = Modifier) {
    val store = BotApp.commands
    val commands by store.commands.collectAsState()
    var editing by remember { mutableStateOf<Command?>(null) }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        floatingActionButton = {
            ExtendedFloatingActionButton(
                text = { Text("פקודה חדשה") },
                icon = {},
                onClick = { editing = Command(name = "", trigger = "") },
            )
        },
    ) { padding ->
        if (commands.isEmpty()) {
            Column(Modifier.padding(padding).padding(24.dp)) {
                Text("אין עדיין פקודות.", style = MaterialTheme.typography.titleMedium)
                Text(
                    "לחץ על 'פקודה חדשה' כדי להגדיר מילת הפעלה משלך — " +
                        "למשל 'מסמך' שישלח קישור קבוע, או 'תמלול' כתגובה להודעה קולית.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        } else {
            LazyColumn(
                Modifier.padding(padding).fillMaxSize().padding(horizontal = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(commands, key = { it.id }) { command ->
                    CommandRow(
                        command = command,
                        onToggle = { store.setEnabled(command.id, it) },
                        onClick = { editing = command },
                    )
                }
            }
        }
    }

    editing?.let { current ->
        CommandEditor(
            initial = current,
            onDismiss = { editing = null },
            onSave = {
                store.upsert(it)
                editing = null
            },
            onDelete = {
                if (current.id != 0L) store.delete(current.id)
                editing = null
            },
        )
    }
}

@Composable
private fun CommandRow(command: Command, onToggle: (Boolean) -> Unit, onClick: () -> Unit) {
    Card(Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Row(
            Modifier.padding(14.dp).fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(Modifier.weight(1f)) {
                Text(command.name.ifBlank { command.trigger }, style = MaterialTheme.typography.titleSmall)
                Text(
                    "«${command.trigger}» · ${actionLabel(command.action)} · ${scopeLabel(command.scope)}",
                    style = MaterialTheme.typography.bodySmall,
                )
                if (command.requireReply) {
                    AssistChip(onClick = {}, label = { Text("רק בתגובה להודעה") })
                }
            }
            Switch(checked = command.enabled, onCheckedChange = onToggle)
        }
    }
}

@Composable
private fun CommandEditor(
    initial: Command,
    onDismiss: () -> Unit,
    onSave: (Command) -> Unit,
    onDelete: () -> Unit,
) {
    var draft by remember { mutableStateOf(initial) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial.id == 0L) "פקודה חדשה" else "עריכת פקודה") },
        confirmButton = {
            TextButton(
                onClick = { onSave(draft) },
                enabled = draft.trigger.isNotBlank(),
            ) { Text("שמור") }
        },
        dismissButton = {
            Row {
                if (initial.id != 0L) TextButton(onClick = onDelete) { Text("מחק") }
                TextButton(onClick = onDismiss) { Text("ביטול") }
            }
        },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()).heightIn(max = 520.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = draft.name,
                    onValueChange = { draft = draft.copy(name = it) },
                    label = { Text("שם הפקודה (לתצוגה בלבד)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = draft.trigger,
                    onValueChange = { draft = draft.copy(trigger = it) },
                    label = { Text("מילת ההפעלה — מה שתכתוב בוואטסאפ") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                EnumPicker(
                    label = "סוג התאמה",
                    options = MatchType.entries,
                    selected = draft.matchType,
                    render = ::matchLabel,
                ) { draft = draft.copy(matchType = it) }
                EnumPicker(
                    label = "היכן פעיל",
                    options = Scope.entries,
                    selected = draft.scope,
                    render = ::scopeLabel,
                ) { draft = draft.copy(scope = it) }
                if (draft.scope == Scope.SPECIFIC) {
                    OutlinedTextField(
                        value = draft.chatFilter,
                        onValueChange = { draft = draft.copy(chatFilter = it) },
                        label = { Text("מספרים/צ'אטים מופרדים בפסיק") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                EnumPicker(
                    label = "פעולה",
                    options = ActionType.entries,
                    selected = draft.action,
                    render = ::actionLabel,
                ) { draft = draft.copy(action = it) }
                EnumPicker(
                    label = "לאן התוצאה מגיעה (בצ'אט של מישהו אחר)",
                    options = Delivery.entries,
                    selected = draft.delivery,
                    render = { deliveryLabel(it, draft.action) },
                ) { draft = draft.copy(delivery = it) }
                OutlinedTextField(
                    value = draft.payload,
                    onValueChange = { draft = draft.copy(payload = it) },
                    label = { Text(payloadLabel(draft.action)) },
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(
                        checked = draft.requireReply,
                        onCheckedChange = { draft = draft.copy(requireReply = it) },
                    )
                    Text("  רק כשמגיבים להודעה אחרת")
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(
                        checked = draft.ownerOnly,
                        onCheckedChange = { draft = draft.copy(ownerOnly = it) },
                    )
                    Text("  רק אני יכול להפעיל")
                }
                OutlinedTextField(
                    value = draft.cooldownSeconds.toString(),
                    onValueChange = {
                        draft = draft.copy(cooldownSeconds = it.filter { c -> c.isDigit() }.toIntOrNull() ?: 0)
                    },
                    label = { Text("השהייה מינימלית בין הפעלות (שניות)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
    )
}

@Composable
private fun <T> EnumPicker(
    label: String,
    options: List<T>,
    selected: T,
    render: (T) -> String,
    onPick: (T) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Column {
        Text(label, style = MaterialTheme.typography.labelMedium)
        OutlinedButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth()) {
            Text(render(selected))
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { option ->
                DropdownMenuItem(
                    text = { Text(render(option)) },
                    onClick = {
                        onPick(option)
                        expanded = false
                    },
                )
            }
        }
    }
}

internal fun matchLabel(type: MatchType) = when (type) {
    MatchType.EXACT -> "מילה מדויקת"
    MatchType.PREFIX -> "מתחיל במילה (עם המשך)"
    MatchType.CONTAINS -> "מכיל את המילה"
    MatchType.REGEX -> "ביטוי רגולרי"
    MatchType.ANY -> "כל הודעה"
}

/** What each destination means for this particular action. */
internal fun deliveryLabel(delivery: Delivery, action: ActionType) = when (delivery) {
    Delivery.AUTO -> if (action.deliversPrivately) {
        "ברירת מחדל · להודעות השמורות"
    } else {
        "ברירת מחדל · לצ'אט"
    }
    Delivery.CHAT -> "לצ'אט — האדם השני רואה"
    Delivery.SAVED -> "להודעות השמורות — רק אתה רואה"
}

internal fun scopeLabel(scope: Scope) = when (scope) {
    Scope.SELF_CHAT -> "הודעות שמורות בלבד"
    Scope.ALL_CHATS -> "כל הצ'אטים"
    Scope.GROUPS -> "קבוצות בלבד"
    Scope.DIRECT_ONLY -> "צ'אטים פרטיים בלבד"
    Scope.SPECIFIC -> "צ'אטים נבחרים"
}

internal fun actionLabel(action: ActionType) = when (action) {
    ActionType.SEND_TEXT -> "שלח טקסט"
    ActionType.SEND_LINK -> "שלח קישור"
    ActionType.SEND_FILE -> "שלח קובץ מהטלפון"
    ActionType.DOWNLOAD -> "הורד מקישור"
    ActionType.TRANSCRIBE -> "תמלול"
    ActionType.SPEAK -> "הקראה"
    ActionType.TRANSCRIBE_AND_SPEAK -> "תמלול + הקראה"
    ActionType.FORWARD -> "העבר לצ'אט אחר"
    ActionType.ALARM -> "קבע התראה"
    ActionType.REMIND -> "תזכורת"
    ActionType.SCHEDULE -> "שליחה מתוזמנת"
    ActionType.GENERATE_IMAGE -> "צור תמונה (שרת)"
    ActionType.EDIT_IMAGE -> "ערוך תמונה (שרת)"
    ActionType.SUMMARIZE -> "סכם שיחה"
    ActionType.ASK_AI -> "שאל AI"
    ActionType.SAVE_MEDIA -> "שמור לגלריה"
    ActionType.STICKER -> "הפוך לסטיקר"
    ActionType.BACKUP -> "גבה הגדרות"
    ActionType.RESTORE -> "שחזר מגיבוי"
    ActionType.IMPORT_COOKIES -> "שמור עוגיות התחברות"
}

private fun payloadLabel(action: ActionType) = when (action) {
    ActionType.SEND_TEXT -> "הטקסט שיישלח — אפשר {arg} {name} {quoted} {link}"
    ActionType.SEND_LINK -> "הקישור (אפשר להוסיף טקסט לפניו)"
    ActionType.SEND_FILE -> "נתיב מלא לקובץ בטלפון"
    ActionType.FORWARD -> "יעדים: מספרים מופרדים בפסיק"
    ActionType.ASK_AI -> "הוראות למודל (ריק = ברירת מחדל)"
    ActionType.SUMMARIZE -> "הוראות לסיכום (ריק = ברירת מחדל)"
    ActionType.GENERATE_IMAGE -> "יחס גובה-רוחב, למשל 1:1 או 16:9 (ריק = ריבוע)"
    ActionType.EDIT_IMAGE -> "איכות: fast, balanced או high (ריק = balanced)"
    else -> "פרמטרים (לא חובה)"
}
