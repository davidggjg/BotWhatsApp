package com.botwhatsapp.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.material3.OutlinedButton
import com.botwhatsapp.app.engine.ServerClient
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import com.botwhatsapp.app.BotApp
import com.botwhatsapp.app.data.BackupFile
import com.botwhatsapp.app.data.CookieJar
import com.botwhatsapp.app.engine.BlueTtsClient
import com.botwhatsapp.app.engine.BlueTtsVoice
import com.botwhatsapp.app.engine.Downloader
import com.botwhatsapp.app.engine.GroqChat
import com.botwhatsapp.app.engine.ReminderScheduler
import com.botwhatsapp.app.engine.TimeParser
import com.botwhatsapp.app.engine.YtDlpUpgrade
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen(modifier: Modifier = Modifier) {
    val settings = BotApp.settings
    val scope = rememberCoroutineScope()

    Column(
        modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Section("כללי") {
            SwitchRow("הבוט פעיל", settings.botEnabled, scope) { settings.setBotEnabled(it) }
            SwitchRow("הפעלה אוטומטית אחרי הדלקת הטלפון", settings.autoStartOnBoot, scope) {
                settings.setAutoStartOnBoot(it)
            }
            SwitchRow("הכל שקט בצ'אטים של אחרים", settings.quietElsewhere, scope) {
                settings.setQuietElsewhere(it)
            }
            Text(
                "דלוק: אף פקודה לא משאירה כלום בצ'אט של מישהו אחר — לא תשובה, " +
                    "לא אימוג'י, לא \"מקליד\" ולא סימון כנקרא, והכל מגיע להודעות " +
                    "השמורות. כבוי: כל פקודה מחליטה בעצמה, לפי ההגדרה שלה " +
                    "בלשונית פקודות.",
                style = MaterialTheme.typography.bodySmall,
            )
            SwitchRow("סמן הודעות כנקראו", settings.markRead, scope) { settings.setMarkRead(it) }
            SwitchRow("הצג 'מקליד…' לפני תשובה", settings.showTyping, scope) { settings.setShowTyping(it) }
            SwitchRow("להופיע אונליין", settings.appearOnline, scope) { settings.setAppearOnline(it) }
            Text(
                "כבוי = אף אחד לא רואה שאתה מחובר רק בגלל שהבוט רץ. " +
                    "המחיר: וואטסאפ גם לא שולח לבוט מי מחובר אצל אחרים.",
                style = MaterialTheme.typography.bodySmall,
            )
        }

        BlueTtsSettingsSection()

        Section("הרשאות הפעלה") {
            SwitchRow("רק אני יכול להפעיל פקודות", settings.ownerOnly, scope) { settings.setOwnerOnly(it) }
            SwitchRow("להגיב גם בקבוצות", settings.respondInGroups, scope) { settings.setRespondInGroups(it) }
            TextRow(
                label = "מספרים נוספים שמורשים (מופרדים בפסיק)",
                flow = settings.allowlist,
                scope = scope,
            ) { settings.setAllowlist(it) }
            Text(
                "ברירת המחדל: רק הודעות ממך מפעילות פקודות, ובקבוצות הבוט שותק לגמרי. " +
                    "כדי לאפשר למישהו אחר, הוסף את מספרו למעלה וכבה את המתג הראשון.",
                style = MaterialTheme.typography.bodySmall,
            )
        }

        Section("Groq (תמלול ו-AI)") {
            TextRow(
                label = "מפתח API של Groq",
                flow = settings.groqApiKey,
                scope = scope,
                secret = true,
            ) { settings.setGroqApiKey(it) }
            TextRow(label = "מודל תמלול", flow = settings.groqSttModel, scope = scope) {
                settings.setGroqSttModel(it)
            }
            GroqModelRow(scope)
            Text(
                "המפתח נשמר רק במכשיר הזה ולא נכלל בקובץ ההתקנה.",
                style = MaterialTheme.typography.bodySmall,
            )
        }

        Section("מנוע ההורדות") {
            var status by remember { mutableStateOf("") }
            var busy by remember { mutableStateOf(false) }
            val context = LocalContext.current
            Text(
                "yt-dlp מתיישן מהר ואתרים משתנים. הוא מתעדכן לבד אחת לשבוע, " +
                    "וכאן אפשר לעדכן מיד כשהורדה מאתר מסוים מפסיקה לעבוד.",
                style = MaterialTheme.typography.bodySmall,
            )
            Button(
                enabled = !busy,
                onClick = {
                    busy = true
                    status = "מעדכן…"
                    scope.launch {
                        status = runCatching { Downloader(context).updateEngine() }
                            .getOrElse { "העדכון נכשל: ${it.message}" }
                        busy = false
                    }
                },
            ) { Text("עדכן עכשיו") }
            SwitchRow("גיבוי להורדות מטיקטוק", settings.tiktokFallback, scope) {
                settings.setTiktokFallback(it)
            }
            Text(
                "כשטיקטוק משנה את האתר ו-yt-dlp נכשל, הקישור נשלח לשירות חיצוני " +
                    "(tikwm.com) שמחזיר קישור ישיר לסרטון. רק הקישור לסרטון נשלח, " +
                    "ורק אחרי כישלון. אפשר לכבות.",
                style = MaterialTheme.typography.bodySmall,
            )
            val installed = remember { YtDlpUpgrade(context).installedVersion() }
            Text(
                installed?.let { "גרסה מותקנת: $it" } ?: "משתמש בגרסה המובנית",
                style = MaterialTheme.typography.bodySmall,
            )
            if (status.isNotEmpty()) Text(status, style = MaterialTheme.typography.bodySmall)
        }

        Section("שרת ביתי") {
            Text(
                "מחשב שדלוק ממילא יכול לעשות את העבודה הכבדה: yt-dlp אמיתי עם ffmpeg, " +
                    "כלומר יוטיוב מעל 720p וקישורים שהטלפון לא מצליח להוריד בכלל. " +
                    "הכתובת והטוקן מודפסים בסוף ההתקנה של השרת.",
                style = MaterialTheme.typography.bodySmall,
            )
            TextRow("כתובת השרת", settings.serverUrl, scope) { settings.setServerUrl(it) }
            TextRow("טוקן", settings.serverToken, scope, secret = true) {
                settings.setServerToken(it)
            }
            Text(
                "הטוקן הוא המפתח לדיסק של המחשב הזה. הוא נשמר רק במכשיר, נשלח רק לכתובת " +
                    "שלמעלה, ולא נכנס לגיבוי אלא אם ביקשת במפורש לכלול סודות.",
                style = MaterialTheme.typography.bodySmall,
            )
            SwitchRow("להעביר הורדות לשרת כשהוא זמין", settings.serverForDownloads, scope) {
                settings.setServerForDownloads(it)
            }
            ServerStatusRow()
        }

        Section("תמונות בענן") {
            Text(
                "Cloudflare Workers AI מצייר ועורך תמונות בלי שהמחשב בבית יהיה דלוק. " +
                    "קודם FLUX.2 klein 4B, ואם הוא נכשל FLUX.1 schnell. " +
                    "אם שניהם נכשלים זה עובר לסטודיו שבמחשב.",
                style = MaterialTheme.typography.bodySmall,
            )
            SwitchRow("לצייר בענן לפני המחשב", settings.cloudImages, scope) {
                settings.setCloudImages(it)
            }
            TextRow("Account ID", settings.cloudflareAccount, scope) {
                settings.setCloudflareAccount(it)
            }
            TextRow("API Token", settings.cloudflareToken, scope, secret = true) {
                settings.setCloudflareToken(it)
            }
            Text(
                "שני אלה נמצאים אצלך בלוח הבקרה של Cloudflare. הם נשמרים רק במכשיר הזה, " +
                    "לא נכללים בקובץ ההתקנה, והטוקן לא נכנס לגיבוי.",
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                "לעריכה: הענן מקטין את התמונה ל-512 פיקסל לפני שהוא עובד עליה, " +
                    "והסטודיו שבמחשב לא. אם איכות העריכה חשובה לך יותר ממהירות, " +
                    "כבה את המתג שלמעלה כשהמחשב דלוק.",
                style = MaterialTheme.typography.bodySmall,
            )
        }

        Section("גיבוי ושחזור") {
            BackupRow()
        }

        Section("עוגיות התחברות") {
            Text(
                "אינסטגרם כמעט לא מראה כלום בלי חשבון, ויוטיוב מבקש לפעמים להוכיח שאתה לא בוט. " +
                    "קובץ cookies מהדפדפן שלך פותר את שניהם. הקובץ נשאר במכשיר, נשלח רק לאתר " +
                    "שהוא שייך לו, ולא נכנס לקובץ ההתקנה או לגיבוי.",
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                "הכי קל: ייצא cookies.txt בדפדפן במחשב, שלח אותו לעצמך בוואטסאפ, " +
                    "וכתוב מעליו \"עוגיות יוטיוב\". אפשר גם לבחור קובץ כאן.",
                style = MaterialTheme.typography.bodySmall,
            )
            CookieJar.Site.entries.toList().forEach { site -> CookieRow(site) }
        }

        Section("תזכורות") {
            val pending by BotApp.reminders.pending.collectAsState()
            val context = LocalContext.current
            if (pending.isEmpty()) {
                Text(
                    "אין כלום בהמתנה. בצ'אט: “תזכיר לי מחר ב-9” מגיע אליך להודעות השמורות, " +
                        "ו“תזמן מחר ב-9 היי” נשלח לאותו צ'אט בזמן שקבעת.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            pending.forEach { reminder ->
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        val kind = if (reminder.deliverTo.isNotBlank()) "📨" else "⏰"
                        Text(
                            "$kind ${TimeParser.describe(reminder.dueAt)}",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        val detail = reminder.text.ifBlank { reminder.link }
                        if (detail.isNotBlank()) {
                            Text(detail.take(80), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    Button(onClick = {
                        ReminderScheduler.cancel(context, reminder.id)
                        BotApp.reminders.delete(reminder.id)
                    }) { Text("בטל") }
                }
            }
        }

        Section("מגבלות") {
            NumberRow("גודל קובץ מרבי לשליחה (MB)", settings.maxUploadMb, scope) {
                settings.setMaxUploadMb(it)
            }
            NumberRow("השהייה לפני תשובה (אלפיות שנייה)", settings.replyDelayMs, scope) {
                settings.setReplyDelayMs(it)
            }
            Text(
                "השהייה קטנה גורמת לבוט להיראות פחות כמו סקריפט אוטומטי.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun BlueTtsSettingsSection() {
    val settings = BotApp.settings
    val scope = rememberCoroutineScope()
    val selectedVoice by settings.blueTtsVoice.collectAsState(initial = "noa")
    val baseUrl by settings.blueTtsBaseUrl.collectAsState(initial = "http://127.0.0.1:8765")
    var voices by remember { mutableStateOf<List<BlueTtsVoice>>(emptyList()) }
    var expanded by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("ברירת מחדל: Noa") }
    var busy by remember { mutableStateOf(false) }

    suspend fun refresh() {
        busy = true
        status = "טוען קולות מ־BlueTTS…"
        val result = runCatching { BlueTtsClient.fetchVoices(baseUrl) }
        result.onSuccess { list ->
            voices = list
            status = if (list.isEmpty()) "לא נמצאו קולות. בדוק ש־BlueTTS פועל ב־Termux."
                else "נמצאו ${list.size} קולות. קולות משוכפלים יופיעו כאן אוטומטית."
        }.onFailure { status = "לא ניתן להתחבר ל־BlueTTS: ${it.message}" }
        busy = false
    }

    LaunchedEffect(Unit) { refresh() }

    Section("דיבור בעברית · BlueTTS") {
        SwitchRow("העדף את BlueTTS המקומי", settings.blueTtsEnabled, scope) {
            settings.setBlueTtsEnabled(it)
        }
        Text(
            "כש־BlueTTS זמין, הבוט משתמש בו. אם השרת כבוי או נכשל, הבוט עובר אוטומטית לדיבור של Android.",
            style = MaterialTheme.typography.bodySmall,
        )
        OutlinedTextField(
            value = baseUrl,
            onValueChange = { value -> scope.launch { settings.setBlueTtsBaseUrl(value) } },
            label = { Text("כתובת שרת BlueTTS") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("קול נבחר: ${voices.firstOrNull { it.id == selectedVoice }?.name ?: selectedVoice}",
                modifier = Modifier.weight(1f))
            BoxForVoiceMenu(
                expanded = expanded,
                onExpandedChange = { expanded = it },
                voices = voices,
                selectedVoice = selectedVoice,
                onSelect = { id ->
                    scope.launch { settings.setBlueTtsVoice(id) }
                    expanded = false
                },
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = !busy, onClick = { scope.launch { refresh() } }) {
                Text(if (busy) "טוען…" else "רענן רשימת קולות")
            }
            TextButton(onClick = { scope.launch { settings.setBlueTtsVoice("noa") } }) {
                Text("אפס ל־Noa")
            }
        }
        Text(status, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun BoxForVoiceMenu(
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    voices: List<BlueTtsVoice>,
    selectedVoice: String,
    onSelect: (String) -> Unit,
) {
    Box {
        Button(onClick = { onExpandedChange(true) }, enabled = voices.isNotEmpty()) {
            Text("בחר קול")
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { onExpandedChange(false) }) {
            voices.forEach { voice ->
                DropdownMenuItem(
                    text = { Text(if (voice.id == selectedVoice) "✓ ${voice.name}" else voice.name) },
                    onClick = { onSelect(voice.id) },
                )
            }
        }
    }
}

/**
 * Asks the server how it is and says so in plain words.
 *
 * Checked on demand rather than continuously: a phone that pings a home
 * machine every few seconds all day spends battery to learn nothing.
 */
@Composable
private fun ServerStatusRow() {
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedButton(
            enabled = !busy,
            onClick = {
                busy = true
                status = "בודק…"
                scope.launch {
                    status = runCatching {
                        if (!ServerClient.configured()) {
                            "לא הוגדר שרת"
                        } else {
                            val health = ServerClient.health(force = true)
                            if (health == null) {
                                ServerClient.whyUnreachable()
                                    .ifBlank { "לא עונה, בלי סיבה ברורה" }
                            } else {
                                val can = health["can"]?.jsonObject
                                val free = health["disk"]?.jsonObject
                                    ?.get("free_gb")?.jsonPrimitive?.content ?: "?"
                                buildString {
                                    append("מחובר · ")
                                    append(
                                        if (can?.get("merge")?.jsonPrimitive?.content == "true") {
                                            "ffmpeg יש"
                                        } else {
                                            "ffmpeg חסר"
                                        },
                                    )
                                    append(" · ")
                                    append("$free GB פנויים")
                                }
                            }
                        }
                    }.getOrElse { "שגיאה: ${it.message}" }
                    busy = false
                }
            },
        ) { Text("בדוק חיבור לשרת") }
        if (status.isNotBlank()) {
            Spacer(Modifier.width(12.dp))
            Text(status, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            content()
        }
    }
}

@Composable
private fun SwitchRow(
    label: String,
    flow: Flow<Boolean>,
    scope: CoroutineScope,
    onChange: suspend (Boolean) -> Unit,
) {
    val value by flow.collectAsState(initial = false)
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, Modifier.weight(1f))
        Switch(checked = value, onCheckedChange = { scope.launch { onChange(it) } })
    }
}

@Composable
private fun TextRow(
    label: String,
    flow: Flow<String>,
    scope: CoroutineScope,
    secret: Boolean = false,
    onChange: suspend (String) -> Unit,
) {
    val value by flow.collectAsState(initial = "")
    OutlinedTextField(
        value = value,
        onValueChange = { scope.launch { onChange(it) } },
        label = { Text(label) },
        singleLine = true,
        visualTransformation = if (secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun NumberRow(
    label: String,
    flow: Flow<Int>,
    scope: CoroutineScope,
    onChange: suspend (Int) -> Unit,
) {
    val value by flow.collectAsState(initial = 0)
    OutlinedTextField(
        value = value.toString(),
        onValueChange = { raw ->
            raw.filter { it.isDigit() }.toIntOrNull()?.let { parsed -> scope.launch { onChange(parsed) } }
        },
        label = { Text(label) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
}

/**
 * One site's cookies: whether we hold any, a button to pick a file, and a way
 * to delete them again. Deleting is the whole revocation story — the bot keeps
 * no copy anywhere else.
 */
@Composable
private fun CookieRow(site: CookieJar.Site) {
    val context = LocalContext.current
    var saved by remember { mutableStateOf(BotApp.cookies.has(site)) }
    var note by remember { mutableStateOf("") }

    val picker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        BotApp.cookies.save(site, context, uri)
            .onSuccess {
                saved = true
                note = "נשמרו $it עוגיות"
            }
            .onFailure { note = it.message ?: "הקובץ לא תקין" }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(site.label)
            Text(
                if (saved) "✅ שמור" else "לא מוגדר",
                style = MaterialTheme.typography.bodySmall,
            )
            if (note.isNotEmpty()) Text(note, style = MaterialTheme.typography.bodySmall)
        }
        if (saved) {
            Button(onClick = {
                BotApp.cookies.clear(site)
                saved = false
                note = "נמחק"
            }) { Text("מחק") }
        } else {
            Button(onClick = { picker.launch(arrayOf("text/*", "application/octet-stream")) }) {
                Text("בחר קובץ")
            }
        }
    }
}

/**
 * Writes the settings and commands to a file, and reads one back.
 *
 * The WhatsApp session is not in it — those keys are the account itself, and a
 * copy would not work on another phone anyway. Re-pairing takes ten seconds.
 */
@Composable
private fun BackupRow() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var note by remember { mutableStateOf("") }
    var withSecrets by remember { mutableStateOf(false) }

    val save = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            note = runCatching {
                val text = BackupFile.export(context, withSecrets)
                context.contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray()) }
                    ?: error("לא ניתן לכתוב לקובץ")
                "הגיבוי נשמר"
            }.getOrElse { "הגיבוי נכשל: ${it.message}" }
        }
    }

    val load = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            note = runCatching {
                val text = context.contentResolver.openInputStream(uri)
                    ?.use { it.readBytes().toString(Charsets.UTF_8) }
                    ?: error("לא ניתן לקרוא את הקובץ")
                val summary = BackupFile.restore(text, replaceCommands = true)
                BotApp.commands.refresh()
                summary
            }.getOrElse { "השחזור נכשל: ${it.message}" }
        }
    }

    Text(
        "הגדרות, פקודות והגדרות המודולים. החיבור לוואטסאפ עצמו לא נכלל — " +
            "אחרי שחזור פשוט סורקים ברקוד מחדש.",
        style = MaterialTheme.typography.bodySmall,
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text("לכלול את מפתח ה-Groq")
            Text(
                "כבוי = הקובץ בטוח להעברה. דלוק = מי שמקבל אותו מקבל גם את המפתח.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Switch(checked = withSecrets, onCheckedChange = { withSecrets = it })
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Button(
            onClick = {
                val stamp = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
                    .format(java.util.Date())
                save.launch("botwhatsapp_backup_$stamp.json")
            },
        ) { Text("גבה לקובץ") }
        Button(onClick = { load.launch(arrayOf("application/json", "text/*")) }) {
            Text("שחזר מקובץ")
        }
    }
    Text(
        "בוואטסאפ: \"גיבוי\" בהודעות השמורות שולח את הקובץ לעצמך, " +
            "ותגובה עליו עם \"שחזור\" מחזירה אותו.",
        style = MaterialTheme.typography.bodySmall,
    )
    if (note.isNotEmpty()) Text(note, style = MaterialTheme.typography.bodySmall)
}

/**
 * The chat model, and a way to ask Groq what is actually available.
 *
 * Groq retires models without notice - a model that answered yesterday returns
 * "decommissioned" today - so the app discovers the name instead of shipping
 * one, and this row is where that can be redone by hand.
 */
@Composable
private fun GroqModelRow(scope: CoroutineScope) {
    val settings = BotApp.settings
    val model by settings.groqChatModel.collectAsState(initial = "")
    var note by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    Text(
        if (model.isBlank()) "מודל AI: ייבחר אוטומטית בשימוש הראשון" else "מודל AI: $model",
        style = MaterialTheme.typography.bodySmall,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(
            enabled = !busy,
            onClick = {
                busy = true
                note = "בודק מול Groq…"
                scope.launch {
                    note = runCatching {
                        val found = GroqChat.discover()
                        settings.setGroqChatModel(found)
                        "נבחר: $found"
                    }.getOrElse { "הבדיקה נכשלה: ${it.message}" }
                    busy = false
                }
            },
        ) { Text("בחר מודל אוטומטית") }
        Button(
            enabled = !busy,
            onClick = {
                busy = true
                note = "טוען רשימה…"
                scope.launch {
                    note = runCatching { GroqChat.listChatModels().joinToString(", ") }
                        .getOrElse { "הרשימה נכשלה: ${it.message}" }
                    busy = false
                }
            },
        ) { Text("הצג מודלים זמינים") }
    }
    if (note.isNotEmpty()) Text(note, style = MaterialTheme.typography.bodySmall)
}
