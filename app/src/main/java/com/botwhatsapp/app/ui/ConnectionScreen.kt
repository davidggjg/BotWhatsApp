package com.botwhatsapp.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.botwhatsapp.app.core.BotBridge
import com.botwhatsapp.app.core.ConnState
import com.botwhatsapp.app.service.BotService
import kotlinx.coroutines.launch

@Composable
fun ConnectionScreen(
    modifier: Modifier = Modifier,
    onRequestBatteryExemption: () -> Unit,
    onOpenAppSettings: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by BotBridge.state.collectAsState()
    val detail by BotBridge.stateDetail.collectAsState()
    val qr by BotBridge.qr.collectAsState()
    val ownJid by BotBridge.ownJid.collectAsState()
    var phone by remember { mutableStateOf("") }
    val pairCode by BotBridge.pairCode.collectAsState()

    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(statusLabel(state), style = MaterialTheme.typography.titleMedium)
                if (ownJid.isNotEmpty()) {
                    Text("מספר מחובר: ${ownJid.substringBefore('@')}", style = MaterialTheme.typography.bodyMedium)
                }
                if (detail.isNotEmpty()) {
                    Text(detail, style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        qr?.let { payload ->
            Card(Modifier.fillMaxWidth()) {
                Column(
                    Modifier.fillMaxWidth().padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        "וואטסאפ ← מכשירים מקושרים ← קישור מכשיר, וסרוק:",
                        textAlign = TextAlign.Center,
                    )
                    encodeQr(payload)?.let { bitmap ->
                        Image(bitmap, contentDescription = "QR", modifier = Modifier.size(260.dp))
                    } ?: Text("לא הצלחתי לייצר ברקוד")
                }
            }
        }

        if (state == ConnState.PAIRING || state == ConnState.LOGGED_OUT) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("או חיבור בקוד במקום ברקוד", style = MaterialTheme.typography.titleSmall)
                    OutlinedTextField(
                        value = phone,
                        onValueChange = { phone = it },
                        label = { Text("מספר בפורמט בינלאומי, למשל 972501234567") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Button(
                        onClick = { scope.launch { BotBridge.pairWithPhone(phone) } },
                        enabled = phone.filter { it.isDigit() }.length >= 10,
                    ) { Text("קבל קוד חיבור") }
                    pairCode?.let { Text("הקוד: $it", style = MaterialTheme.typography.headlineSmall) }
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { BotService.start(context) }) { Text("הפעל") }
            OutlinedButton(onClick = { BotService.reconnect(context) }) { Text("חבר מחדש") }
            OutlinedButton(onClick = { BotService.stop(context) }) { Text("עצור") }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("כדי שהבוט לא יתנתק", style = MaterialTheme.typography.titleSmall)
                Text(
                    "1. לחץ על הכפתור למטה ובחר 'אפשר' / 'ללא הגבלה'.\n\n" +
                        "2. בסמסונג, הדרך הבטוחה: לחץ 'הגדרות אפליקציה' ← סוללה ← " +
                        "בחר 'ללא הגבלה'.\n\n" +
                        "3. ובנוסף: הגדרות הטלפון ← טיפול במכשיר ← סוללה ← " +
                        "מגבלות שימוש ברקע ← 'אפליקציות ישנות' — ודא ש-BotWhatsApp " +
                        "לא ברשימה הזו.\n\n" +
                        "4. אל תכבה את ההתראה הקבועה — היא מה שמחזיק את החיבור.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onRequestBatteryExemption) { Text("בטל חיסכון בסוללה") }
                    OutlinedButton(onClick = onOpenAppSettings) { Text("הגדרות אפליקציה") }
                }
            }
        }

        OutlinedButton(onClick = { scope.launch { BotBridge.logout() } }) {
            Text("נתק את המכשיר מוואטסאפ")
        }
    }
}

private fun statusLabel(state: ConnState): String = when (state) {
    ConnState.STOPPED -> "מופסק"
    ConnState.CONNECTING -> "מתחבר…"
    ConnState.PAIRING -> "ממתין לקישור מכשיר"
    ConnState.CONNECTED -> "מחובר ✅"
    ConnState.DISCONNECTED -> "מנותק — מנסה להתחבר מחדש"
    ConnState.LOGGED_OUT -> "המכשיר הוסר מוואטסאפ"
    ConnState.ERROR -> "שגיאה"
}
