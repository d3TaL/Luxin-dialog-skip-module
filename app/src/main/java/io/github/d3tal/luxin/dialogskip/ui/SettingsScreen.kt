package io.github.d3tal.luxin.dialogskip.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.d3tal.luxin.dialogskip.diagnostics.ClickStats
import io.github.d3tal.luxin.dialogskip.service.DialogSkipAccessibilityService.EngineState
import io.github.d3tal.luxin.dialogskip.settings.ModulePrefs
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToInt

private val LuxinDarkColors = darkColorScheme(
    primary = Color(0xFFD3BC8E),
    onPrimary = Color(0xFF262015),
    primaryContainer = Color(0xFF3A3224),
    onPrimaryContainer = Color(0xFFECE5D8),
    background = Color(0xFF141319),
    onBackground = Color(0xFFECE5D8),
    surface = Color(0xFF1C1B22),
    onSurface = Color(0xFFECE5D8),
    surfaceVariant = Color(0xFF26252F),
    onSurfaceVariant = Color(0xFFB8B0A2),
    errorContainer = Color(0xFF471C1F),
    onErrorContainer = Color(0xFFFFDAD6),
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    prefs: ModulePrefs,
    a11yEnabledInSystem: Boolean,
    a11yConnected: Boolean,
    canTakeScreenshot: Boolean,
    engineState: EngineState,
    overlayPermGranted: Boolean,
    overlayRunning: Boolean,
    stats: ClickStats,
    logLines: List<String>,
    lastTestResult: String?,
    onOpenA11ySettings: () -> Unit,
    onOpenOverlaySettings: () -> Unit,
    onStartOverlay: () -> Unit,
    onStopOverlay: () -> Unit,
    onTestTapAt: (x: Float?, y: Float?) -> Unit,
    onExportLogs: () -> Unit,
    onCopyLogs: () -> Unit,
    onClearLogs: () -> Unit,
) {
    val settings by prefs.settingsFlow.collectAsState(initial = ModulePrefs.defaultSettings())
    val scope = rememberCoroutineScope()

    var selfTestHits by remember { mutableIntStateOf(0) }
    var selfTestCenter by remember { mutableStateOf<Offset?>(null) }
    val hostView = LocalView.current

    MaterialTheme(colorScheme = LuxinDarkColors) {
        Scaffold(
            topBar = {
                TopAppBar(title = { Text("Luxin · Пропуск диалогов") })
            },
        ) { padding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(16.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                val a11yFullyReady = a11yEnabledInSystem && a11yConnected && (!settings.autoDetectDialogue || canTakeScreenshot)
                StatusCard(
                    title = "Служба спец. возможностей",
                    ok = a11yFullyReady,
                    okText = if (canTakeScreenshot) {
                        "Подключена · клики и авто-распознавание диалогов готовы"
                    } else {
                        "Подключена (ручной режим)"
                    },
                    badText = when {
                        a11yConnected && settings.autoDetectDialogue && !canTakeScreenshot ->
                            "Нужен доступ к скриншоту для авто-детекта ▶: выключите и заново включите службу 1 раз"
                        a11yEnabledInSystem && !a11yConnected ->
                            "Включена в системе, но процесс не подключён — выключите и включите её заново"
                        else ->
                            "Выключена — клики невозможны"
                    },
                    actionLabel = "Открыть настройки",
                    onAction = onOpenA11ySettings,
                )

                StatusCard(
                    title = "Плавающий оверлей",
                    ok = overlayPermGranted,
                    okText = if (overlayRunning) {
                        "Разрешение выдано · оверлей активен (⚙ настройки · — свернуть)"
                    } else {
                        "Разрешение выдано · оверлей скрыт"
                    },
                    badText = "Нет разрешения — оверлей и настройки поверх игры недоступны",
                    actionLabel = "Выдать",
                    onAction = onOpenOverlaySettings,
                )

                // Overlay controls card
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Плавающая панель поверх игры", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "На панели: AUTO/ON, цель ◎, настройки ⚙ и сворачивание — в компактную точку. " +
                                "Полное скрытие с экрана доступно в ⚙ или в уведомлении (авто-детектор продолжит работать).",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = onStartOverlay, enabled = overlayPermGranted) {
                                Text(if (overlayRunning) "Показать / развернуть" else "Показать оверлей")
                            }
                            OutlinedButton(onClick = onStopOverlay, enabled = overlayRunning) {
                                Text("Закрыть")
                            }
                        }
                        SwitchRow(
                            title = "Восстанавливать оверлей после перезагрузки",
                            checked = settings.restoreOnBoot,
                            onCheckedChange = { scope.launch { prefs.setRestoreOnBoot(it) } },
                        )
                    }
                }

                // Main enable switch + auto-detect mode + gesture self-test
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    if (settings.autoDetectDialogue) "Авто-пропуск диалогов" else "Ручной автоклик",
                                    style = MaterialTheme.typography.titleMedium,
                                )
                                Text(
                                    when {
                                        !settings.enabled -> "Выключен"
                                        engineState == EngineState.AUTO_CLICKING -> "Диалог найден — кликаю!"
                                        engineState == EngineState.WATCHING -> "Жду иконку ▶ слева сверху в игре"
                                        else -> "Активен (на паузе пока открыт этот экран)"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Switch(
                                checked = settings.enabled,
                                onCheckedChange = { scope.launch { prefs.setEnabled(it) } },
                                enabled = a11yConnected,
                            )
                        }

                        SwitchRow(
                            title = "Авто-распознавание диалогов, катсцен и всплывашек (▶ / ромб)",
                            checked = settings.autoDetectDialogue,
                            onCheckedChange = { scope.launch { prefs.setAutoDetectDialogue(it) } },
                        )
                        if (settings.autoDetectDialogue) {
                            SwitchRow(
                                title = "Автоподстройка точки клика под высоту бара и выбора",
                                checked = settings.autoAdaptTapPoint,
                                onCheckedChange = { scope.launch { prefs.setAutoAdaptTapPoint(it) } },
                            )
                            Text(
                                "Выбор варианта ответа (для автоподстройки):",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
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
                        }

                        Text(
                            "Статистика: успешно ${stats.completed} · отменено ${stats.cancelled} · ошибок ${stats.failed}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedButton(
                                onClick = {
                                    val c = selfTestCenter
                                    onTestTapAt(c?.x, c?.y)
                                },
                                enabled = a11yConnected && selfTestCenter != null,
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("Тест жеста →")
                            }
                            Button(
                                onClick = { selfTestHits++ },
                                modifier = Modifier
                                    .weight(1f)
                                    .onGloballyPositioned { coords ->
                                        val loc = IntArray(2)
                                        hostView.getLocationOnScreen(loc)
                                        val pos = coords.positionInRoot()
                                        selfTestCenter = Offset(
                                            x = loc[0] + pos.x + coords.size.width / 2f,
                                            y = loc[1] + pos.y + coords.size.height / 2f,
                                        )
                                    },
                            ) {
                                Text("Мишень: $selfTestHits")
                            }
                        }

                        if (!lastTestResult.isNullOrBlank()) {
                            Text(
                                text = lastTestResult,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }

                // Interval card
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        val cps = 1000.0 / settings.clickDelayMs.coerceAtLeast(1)
                        Text(
                            String.format(Locale.US, "Интервал автоклика: %d мс (%.1f/сек)", settings.clickDelayMs, cps),
                            style = MaterialTheme.typography.titleMedium,
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(50, 100, 200, 450).forEach { ms ->
                                FilterChip(
                                    selected = settings.clickDelayMs == ms,
                                    onClick = { scope.launch { prefs.setClickDelayMs(ms) } },
                                    label = { Text("$ms мс") },
                                )
                            }
                        }
                        Slider(
                            value = settings.clickDelayMs.toFloat(),
                            onValueChange = {
                                val snapped = ((it / 10f).roundToInt() * 10)
                                    .coerceIn(ModulePrefs.MIN_CLICK_DELAY_MS, ModulePrefs.MAX_CLICK_DELAY_MS)
                                scope.launch { prefs.setClickDelayMs(snapped) }
                            },
                            valueRange = ModulePrefs.MIN_CLICK_DELAY_MS.toFloat()..ModulePrefs.MAX_CLICK_DELAY_MS.toFloat(),
                        )
                        Text(
                            "Длительность нажатия: ${settings.gestureDurationMs} мс",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Slider(
                            value = settings.gestureDurationMs.toFloat(),
                            onValueChange = { scope.launch { prefs.setGestureDurationMs(it.roundToInt()) } },
                            valueRange = ModulePrefs.MIN_GESTURE_DURATION_MS.toFloat()..ModulePrefs.MAX_GESTURE_DURATION_MS.toFloat(),
                        )
                    }
                }

                // Target coordinates card
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Точка клика", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Можно выбрать готовый пресет для Genshin или перетащить цель ◎ прямо в оверлее.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = {
                                    scope.launch {
                                        prefs.setCoords(0.72f, 0.64f)
                                        prefs.setUseMultiPointProbe(true)
                                    }
                                },
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("Выбор + диалог (72/64)")
                            }
                            OutlinedButton(
                                onClick = {
                                    scope.launch {
                                        prefs.setCoords(0.50f, 0.95f)
                                        prefs.setUseMultiPointProbe(false)
                                    }
                                },
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("Только ромб (50/95)")
                            }
                        }
                        Text("X: ${(settings.coordXPercent * 100).roundToInt()}%")
                        Slider(
                            value = settings.coordXPercent,
                            onValueChange = { scope.launch { prefs.setCoordXPercent(it) } },
                            valueRange = ModulePrefs.MIN_COORD_PERCENT..ModulePrefs.MAX_COORD_PERCENT,
                        )
                        Text("Y: ${(settings.coordYPercent * 100).roundToInt()}%")
                        Slider(
                            value = settings.coordYPercent,
                            onValueChange = { scope.launch { prefs.setCoordYPercent(it) } },
                            valueRange = ModulePrefs.MIN_COORD_PERCENT..ModulePrefs.MAX_COORD_PERCENT,
                        )
                        SwitchRow(
                            title = "Показывать маркер цели на экране",
                            checked = settings.showTargetMarker,
                            onCheckedChange = { scope.launch { prefs.setShowTargetMarker(it) } },
                        )
                        SwitchRow(
                            title = "Разброс Y (±2% для 1–4 строк диалога)",
                            checked = settings.useMultiPointProbe,
                            onCheckedChange = { scope.launch { prefs.setUseMultiPointProbe(it) } },
                        )
                    }
                }

                // Filters & optional a11y tree detection
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Режим работы", style = MaterialTheme.typography.titleMedium)
                        SwitchRow(
                            title = "Только когда открыт Genshin Impact",
                            checked = settings.onlyInGenshin,
                            onCheckedChange = { scope.launch { prefs.setOnlyInGenshin(it) } },
                        )
                        SwitchRow(
                            title = "Искать кнопки по тексту (a11y, для не-Unity)",
                            checked = settings.useTextDetect,
                            onCheckedChange = { scope.launch { prefs.setUseTextDetect(it) } },
                        )
                        if (settings.useTextDetect) {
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
                        }
                    }
                }

                // Diagnostics & log export card
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Диагностика и экспорт логов", style = MaterialTheme.typography.titleMedium)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Button(
                                onClick = onExportLogs,
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Экспорт .txt")
                            }
                            OutlinedButton(onClick = onCopyLogs) {
                                Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Копир.")
                            }
                            TextButton(onClick = onClearLogs) {
                                Icon(Icons.Default.DeleteOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                            }
                        }
                        if (!stats.lastError.isNullOrBlank()) {
                            Text(
                                text = "Последняя ошибка: ${stats.lastError}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 100.dp, max = 240.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color(0xFF111016))
                                .verticalScroll(rememberScrollState())
                                .padding(10.dp),
                        ) {
                            val text = if (logLines.isEmpty()) {
                                "Событий пока нет."
                            } else {
                                logLines.takeLast(80).joinToString("\n")
                            }
                            Text(
                                text = text,
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp,
                                    lineHeight = 15.sp,
                                ),
                                color = Color(0xFFC9C2B5),
                            )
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
            containerColor = if (ok) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.errorContainer
            },
        ),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(if (ok) okText else badText, style = MaterialTheme.typography.bodySmall)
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
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
