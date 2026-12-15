package com.botwhatsapp.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.botwhatsapp.app.BotApp
import com.botwhatsapp.app.modules.BotModule
import com.botwhatsapp.app.modules.ModuleRegistry
import com.botwhatsapp.app.modules.ModuleSetting
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Lists the bot's features, each with its own switch and its own settings.
 *
 * Nothing here knows what any particular module does: it renders whatever the
 * module declares, so a new feature needs no change to this screen.
 */
@Composable
fun ModulesScreen(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val registry = remember { ModuleRegistry(context.applicationContext) }

    Column(
        modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            "כל יכולת של הבוט היא מודול נפרד שאפשר להדליק, לכבות ולכוון בנפרד.",
            style = MaterialTheme.typography.bodySmall,
        )

        registry.modules.forEach { module ->
            ModuleCard(module)
        }
    }
}

@Composable
private fun ModuleCard(module: BotModule) {
    val scope = rememberCoroutineScope()
    val store = remember(module.id) { BotApp.modules.scope(module.id) }
    val enabled by store.flag(ModuleRegistry.ENABLED, module.enabledByDefault)
        .collectAsState(initial = module.enabledByDefault)

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(module.title, style = MaterialTheme.typography.titleSmall)
                Switch(
                    checked = enabled,
                    onCheckedChange = { value ->
                        scope.launch { store.setFlag(ModuleRegistry.ENABLED, value) }
                    },
                )
            }
            Text(module.description, style = MaterialTheme.typography.bodySmall)

            if (enabled && module.settings.isNotEmpty()) {
                HorizontalDivider()
                module.settings.forEach { setting ->
                    SettingRow(module, setting)
                }
            }
        }
    }
}

@Composable
private fun SettingRow(module: BotModule, setting: ModuleSetting) {
    val scope = rememberCoroutineScope()
    val store = remember(module.id) { BotApp.modules.scope(module.id) }

    when (setting) {
        is ModuleSetting.Toggle -> {
            val value by store.flag(setting.key, setting.default)
                .collectAsState(initial = setting.default)
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(setting.label, style = MaterialTheme.typography.bodyMedium)
                    if (setting.help.isNotBlank()) {
                        Text(setting.help, style = MaterialTheme.typography.bodySmall)
                    }
                }
                Switch(
                    checked = value,
                    onCheckedChange = { scope.launch { store.setFlag(setting.key, it) } },
                )
            }
        }

        is ModuleSetting.Text -> {
            // Loaded once, so typing is not fought by the stored value.
            val initial by produceState(initialValue = null as String?, module.id, setting.key) {
                value = store.text(setting.key, setting.default).first()
            }
            initial?.let { loaded ->
                var text by remember(module.id, setting.key) { mutableStateOf(loaded) }
                OutlinedTextField(
                    value = text,
                    onValueChange = {
                        text = it
                        scope.launch { store.setText(setting.key, it) }
                    },
                    label = { Text(setting.label) },
                    supportingText = {
                        if (setting.help.isNotBlank()) Text(setting.help)
                    },
                    singleLine = !setting.multiline,
                    minLines = if (setting.multiline) 2 else 1,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        is ModuleSetting.Action -> {
            var result by remember(module.id, setting.key) { mutableStateOf("") }
            Column {
                Text(setting.label, style = MaterialTheme.typography.bodyMedium)
                if (setting.help.isNotBlank()) {
                    Text(setting.help, style = MaterialTheme.typography.bodySmall)
                }
                Button(onClick = {
                    scope.launch { result = runCatching { setting.run() }.getOrElse { "נכשל: ${it.message}" } }
                }) { Text(setting.button) }
                if (result.isNotBlank()) {
                    Text(result, style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        is ModuleSetting.Number -> {
            val initial by produceState(initialValue = null as Int?, module.id, setting.key) {
                value = store.number(setting.key, setting.default).first()
            }
            initial?.let { loaded ->
                var text by remember(module.id, setting.key) { mutableStateOf(loaded.toString()) }
                OutlinedTextField(
                    value = text,
                    onValueChange = { entered ->
                        text = entered.filter { it.isDigit() }
                        text.toIntOrNull()?.let { number ->
                            scope.launch { store.setNumber(setting.key, number) }
                        }
                    },
                    label = { Text(setting.label) },
                    supportingText = {
                        if (setting.help.isNotBlank()) Text(setting.help)
                    },
                    singleLine = true,
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                        keyboardType = KeyboardType.Number,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}
