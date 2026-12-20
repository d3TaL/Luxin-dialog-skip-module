package io.github.d3tal.luxin.dialogskip.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.d3tal.luxin.dialogskip.settings.ModulePrefs
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    prefs: ModulePrefs,
    a11yEnabled: Boolean,
    overlayPermGranted: Boolean,
    onOpenA11ySettings: () -> Unit,
    onOpenOverlaySettings: () -> Unit,
    onStartOverlay: () -> Unit,
    onStopOverlay: () -> Unit,
) {
    val settings by prefs.settingsFlow.collectAsState(
        initial = ModulePrefs.Settings(
            enabled = false,
            showOverlay = true,
            useTextDetect = true,
            useCoordFallback = true,
            clickDelayMs = 450,
            coordXPercent = 0.50f,
            coordYPercent = 0.91f,
            choiceMode = ModulePrefs.ChoiceMode.PICK_LAST,
            restoreOnBoot = false,
        )
    )
    val scope = rememberCoroutineScope()

    MaterialTheme(colorScheme = darkColorScheme()) {
        Scaffold(
            topBar = {
                TopAppBar(title = { Text("Luxin · Пропуск диалогов") })
            }
        ) { padding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(16.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                StatusCard(
                    title = "Служба спец. возможностей",
                    ok = a11yEnabled,
                    okText = "Включена",
                    badText = "Выключена — клики невозможны",
                    actionLabel = "Открыть настройки",
                    onAction = onOpenA11ySettings
                )
                StatusCard(
                    title = "Разрешение оверлея",
                    ok = overlayPermGranted,
                    okText = "Выдано",
                    badText = "Нет — плавающая кнопка недоступна",
                    actionLabel = "Выдать",
                    onAction = onOpenOverlaySettings
                )

                Card(Modifier.fillMaxWidth()) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Пропуск включён", style = MaterialTheme.typography.titleMedium)
                            Text(
                                if (settings.enabled) "Активен" else "Пауза",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        Switch(
                            checked = settings.enabled,
                            onCheckedChange = { scope.launch { prefs.setEnabled(it) } },
                            enabled = a11yEnabled
                        )
                    }
                }

                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Варианты ответа", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Когда справа появляются кнопки выбора",
                            style = MaterialTheme.typography.bodySmall
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ChoiceChip("Последний", settings.choiceMode == ModulePrefs.ChoiceMode.PICK_LAST) {
                                scope.launch { prefs.setChoiceMode(ModulePrefs.ChoiceMode.PICK_LAST) }
                            }
                            ChoiceChip("Первый", settings.choiceMode == ModulePrefs.ChoiceMode.PICK_FIRST) {
                                scope.launch { prefs.setChoiceMode(ModulePrefs.ChoiceMode.PICK_FIRST) }
                            }
                            ChoiceChip("Не трогать", settings.choiceMode == ModulePrefs.ChoiceMode.IGNORE) {
                                scope.launch { prefs.setChoiceMode(ModulePrefs.ChoiceMode.IGNORE) }
                            }
                        }
                        Text(
                            "«Последний» обычно = «Мне нужно идти» / «Нет времени».",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }

                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Детект", style = MaterialTheme.typography.titleMedium)
                        SwitchRow(
                            title = "Искать кнопки по тексту (a11y)",
                            checked = settings.useTextDetect,
                            onCheckedChange = { scope.launch { prefs.setUseTextDetect(it) } }
                        )
                        SwitchRow(
                            title = "Клик в зону «продолжить» (ромб)",
                            checked = settings.useCoordFallback,
                            onCheckedChange = { scope.launch { prefs.setUseCoordFallback(it) } }
                        )
                    }
                }

                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Text(
                            "Задержка: ${settings.clickDelayMs} мс",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Slider(
                            value = settings.clickDelayMs.toFloat(),
                            onValueChange = { scope.launch { prefs.setClickDelayMs(it.toInt()) } },
                            valueRange = 150f..2000f,
                            steps = 36
                        )
                    }
                }

                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Зона «продолжить» (жёлтый ромб)", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Ромб всегда снизу по центру, но высота блока текста меняется — " +
                                "модуль пробует 3 уровня Y вокруг выбранного.",
                            style = MaterialTheme.typography.bodySmall
                        )
                        Text("X (центр): ${(settings.coordXPercent * 100).toInt()}%")
                        Slider(
                            value = settings.coordXPercent,
                            onValueChange = { scope.launch { prefs.setCoordXPercent(it) } },
                            valueRange = 0.35f..0.65f
                        )
                        Text("Y (база): ${(settings.coordYPercent * 100).toInt()}%")
                        Slider(
                            value = settings.coordYPercent,
                            onValueChange = { scope.launch { prefs.setCoordYPercent(it) } },
                            valueRange = 0.78f..0.96f
                        )
                    }
                }

                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Плавающая кнопка", style = MaterialTheme.typography.titleMedium)
                        SwitchRow(
                            title = "Показывать оверлей",
                            checked = settings.showOverlay,
                            onCheckedChange = { scope.launch { prefs.setShowOverlay(it) } }
                        )
                        SwitchRow(
                            title = "Восстанавливать после перезагрузки",
                            checked = settings.restoreOnBoot,
                            onCheckedChange = { scope.launch { prefs.setRestoreOnBoot(it) } }
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = onStartOverlay, enabled = overlayPermGranted) {
                                Text("Показать")
                            }
                            OutlinedButton(onClick = onStopOverlay) {
                                Text("Скрыть")
                            }
                        }
                    }
                }

                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

@Composable
private fun ChoiceChip(label: String, selected: Boolean, onClick: () -> Unit) {
    FilterChip(selected = selected, onClick = onClick, label = { Text(label) })
}

@Composable
private fun StatusCard(
    title: String,
    ok: Boolean,
    okText: String,
    badText: String,
    actionLabel: String,
    onAction: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (ok)
                MaterialTheme.colorScheme.primaryContainer
            else
                MaterialTheme.colorScheme.errorContainer
        )
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(if (ok) okText else badText)
            if (!ok) {
                Button(onClick = onAction) { Text(actionLabel) }
            }
        }
    }
}

@Composable
private fun SwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(title, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
