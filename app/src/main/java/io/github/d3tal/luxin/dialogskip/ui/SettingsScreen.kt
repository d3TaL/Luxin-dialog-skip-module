package io.github.d3tal.luxin.dialogskip.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import io.github.d3tal.luxin.dialogskip.macro.MacroPreset
import io.github.d3tal.luxin.dialogskip.macro.MacroProgress
import io.github.d3tal.luxin.dialogskip.macro.ScreenSector
import io.github.d3tal.luxin.dialogskip.service.DialogSkipAccessibilityService.EngineState
import io.github.d3tal.luxin.dialogskip.settings.ModulePrefs
import io.github.d3tal.luxin.dialogskip.shizuku.ShizukuRecorderController.ShizukuStatus
import kotlinx.coroutines.launch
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
    initialTab: Int,
    a11yEnabledInSystem: Boolean,
    a11yConnected: Boolean,
    canTakeScreenshot: Boolean,
    engineState: EngineState,
    overlayPermGranted: Boolean,
    overlayRunning: Boolean,
    presets: List<MacroPreset>,
    selectedPresetId: String?,
    sectors: List<ScreenSector>,
    macroProgress: MacroProgress?,
    shizukuStatus: ShizukuStatus,
    onOpenA11ySettings: () -> Unit,
    onOpenOverlaySettings: () -> Unit,
    onStartOverlay: () -> Unit,
    onStopOverlay: () -> Unit,
    onRunPreset: (MacroPreset) -> Unit,
    onStopPreset: () -> Unit,
    onLaunchStepPicker: (presetId: String, isSwipe: Boolean) -> Unit,
    onLaunchSectorMarkup: () -> Unit,
    onLaunchInGameSteps: () -> Unit,
    onStartLiveRecord: () -> Unit,
    onRequestShizukuPermission: () -> Unit,
    onAutoAdaptSectors: () -> Unit,
    onCopyPresetJson: (MacroPreset) -> Unit,
    onImportPresetJson: () -> Unit,
    onExportLogs: () -> Unit,
    onCopyLogs: () -> Unit,
    onClearLogs: () -> Unit,
) {
    val settings by prefs.settingsFlow.collectAsState(initial = ModulePrefs.defaultSettings())
    val scope = rememberCoroutineScope()
    var selectedTab by remember { mutableIntStateOf(initialTab) }
    var showSupport by remember { mutableStateOf(false) }

    LaunchedEffect(initialTab) {
        selectedTab = initialTab
    }

    val needA11ySetup = !(a11yEnabledInSystem && a11yConnected)
    val needAutoRefresh = a11yConnected && settings.autoDetectDialogue && !canTakeScreenshot

    MaterialTheme(colorScheme = LuxinDarkColors) {
        Scaffold(
            topBar = {
                Column {
                    TopAppBar(title = { Text("Luxin Tap") })
                    TabRow(selectedTabIndex = selectedTab) {
                        Tab(
                            selected = selectedTab == 0,
                            onClick = { selectedTab = 0 },
                            text = { Text("Автоклик") },
                        )
                        Tab(
                            selected = selectedTab == 1,
                            onClick = { selectedTab = 1 },
                            text = { Text("Пресеты") },
                        )
                    }
                }
            },
        ) { padding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                if (selectedTab == 1) {
                    if (needA11ySetup) {
                        PermissionBanner(
                            title = "Доступ к нажатиям",
                            body = "Включите «Luxin Tap» в разделе Спец. возможности, чтобы запускать пресеты.",
                            actionLabel = "Открыть настройки",
                            onAction = onOpenA11ySettings,
                        )
                        Spacer(Modifier.height(10.dp))
                    }
                    PresetsTabContent(
                        presets = presets,
                        selectedPresetId = selectedPresetId,
                        sectors = sectors,
                        a11yConnected = a11yConnected,
                        overlayPermGranted = overlayPermGranted,
                        macroProgress = macroProgress,
                        shizukuStatus = shizukuStatus,
                        onRunPreset = onRunPreset,
                        onStopPreset = onStopPreset,
                        onLaunchStepPicker = onLaunchStepPicker,
                        onLaunchSectorMarkup = onLaunchSectorMarkup,
                        onLaunchInGameSteps = onLaunchInGameSteps,
                        onStartLiveRecord = onStartLiveRecord,
                        onRequestShizukuPermission = onRequestShizukuPermission,
                        onAutoAdaptSectors = onAutoAdaptSectors,
                        onCopyPresetJson = onCopyPresetJson,
                        onImportPresetJson = onImportPresetJson,
                    )
                    return@Column
                }

                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (needA11ySetup || needAutoRefresh) {
                        PermissionBanner(
                            title = if (needA11ySetup) "Доступ к нажатиям" else "Обновите доступ для «Авто»",
                            body = if (needA11ySetup) {
                                "Включите «Luxin Tap» в разделе Спец. возможности, чтобы автонажатие заработало."
                            } else {
                                "Выключите и снова включите «Luxin Tap» в Спец. возможностях 1 раз."
                            },
                            actionLabel = "Открыть настройки",
                            onAction = onOpenA11ySettings,
                        )
                    }

                    if (!overlayPermGranted) {
                        PermissionBanner(
                            title = "Поверх других приложений",
                            body = "Разрешите отображение поверх окон, чтобы пользоваться плавающей кнопкой.",
                            actionLabel = "Разрешить",
                            onAction = onOpenOverlaySettings,
                        )
                    }

                    // 1. Mode Card: Выкл / Авто / Вкл
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("Режим работы", style = MaterialTheme.typography.titleMedium)
                            val isOff = !settings.enabled && engineState != EngineState.MACRO_RUNNING
                            val isAuto = settings.enabled && settings.autoDetectDialogue
                            val isManual = settings.enabled && !settings.autoDetectDialogue

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                ModeButton(
                                    label = "Выкл",
                                    selected = isOff,
                                    activeColor = Color(0xFF585666),
                                    enabled = true,
                                    modifier = Modifier.weight(1f),
                                    onClick = {
                                        onStopPreset()
                                        scope.launch { prefs.setEnabled(false) }
                                    },
                                )
                                ModeButton(
                                    label = "Авто",
                                    selected = isAuto,
                                    activeColor = Color(0xFFB58A3A),
                                    enabled = a11yConnected,
                                    modifier = Modifier.weight(1f),
                                    onClick = {
                                        scope.launch {
                                            prefs.setAutoDetectDialogue(true)
                                            prefs.setEnabled(true)
                                        }
                                    },
                                )
                                ModeButton(
                                    label = "Вкл",
                                    selected = isManual,
                                    activeColor = Color(0xFF388E3C),
                                    enabled = a11yConnected,
                                    modifier = Modifier.weight(1f),
                                    onClick = {
                                        scope.launch {
                                            prefs.setAutoDetectDialogue(false)
                                            prefs.setEnabled(true)
                                        }
                                    },
                                )
                            }

                            Text(
                                text = when {
                                    engineState == EngineState.MACRO_RUNNING -> "Выполняется пресет (${macroProgress?.presetName ?: ""})"
                                    isOff -> "Сейчас выключено"
                                    engineState == EngineState.AUTO_CLICKING -> "Авто · активно"
                                    isAuto -> "Авто · само включается и останавливается"
                                    else -> "Включено · постоянные нажатия"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    // 2. Floating Button Card
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("Плавающая кнопка", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "Короткое нажатие — переключить режим, удержание — настройки и запуск пресетов поверх экрана.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = onStartOverlay,
                                    enabled = overlayPermGranted,
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text(if (overlayRunning) "Показать кнопку" else "Запустить кнопку")
                                }
                                if (overlayRunning) {
                                    OutlinedButton(onClick = onStopOverlay) {
                                        Text("Убрать")
                                    }
                                }
                            }
                            SwitchRow(
                                title = "Запускать после перезагрузки",
                                checked = settings.restoreOnBoot,
                                onCheckedChange = { scope.launch { prefs.setRestoreOnBoot(it) } },
                            )
                        }
                    }

                    // 3. Delay Card
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                "Задержка нажатия: ${settings.clickDelayMs} мс",
                                style = MaterialTheme.typography.titleMedium,
                            )
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf(50, 100, 200, 400).forEach { ms ->
                                    FilterChip(
                                        selected = settings.clickDelayMs == ms,
                                        onClick = { scope.launch { prefs.setClickDelayMs(ms) } },
                                        label = { Text("$ms мс") },
                                    )
                                }
                            }
                            Slider(
                                value = settings.clickDelayMs.coerceIn(50, 1000).toFloat(),
                                onValueChange = {
                                    val snapped = ((it / 10f).roundToInt() * 10).coerceIn(50, 1000)
                                    scope.launch { prefs.setClickDelayMs(snapped) }
                                },
                                valueRange = 50f..1000f,
                            )
                        }
                    }

                    // 4. Tap Point Card
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Корректировка нажатия", style = MaterialTheme.typography.titleMedium)
                            SwitchRow(
                                title = "Автоподстройка точки",
                                checked = settings.autoAdaptTapPoint,
                                onCheckedChange = { scope.launch { prefs.setAutoAdaptTapPoint(it) } },
                            )
                            Text(
                                "Горизонталь (X): ${(settings.coordXPercent * 100).roundToInt()}%",
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Slider(
                                value = settings.coordXPercent,
                                onValueChange = { scope.launch { prefs.setCoordXPercent(it) } },
                                valueRange = ModulePrefs.MIN_COORD_PERCENT..ModulePrefs.MAX_COORD_PERCENT,
                            )
                            Text(
                                "Вертикаль (Y): ${(settings.coordYPercent * 100).roundToInt()}%",
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Slider(
                                value = settings.coordYPercent,
                                onValueChange = { scope.launch { prefs.setCoordYPercent(it) } },
                                valueRange = ModulePrefs.MIN_COORD_PERCENT..ModulePrefs.MAX_COORD_PERCENT,
                            )
                            SwitchRow(
                                title = "Показывать метку точки",
                                checked = settings.showTargetMarker,
                                onCheckedChange = { scope.launch { prefs.setShowTargetMarker(it) } },
                            )
                            Text(
                                "Позиция при выборе",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                ChoiceChip("Нижняя", settings.choiceMode == ModulePrefs.ChoiceMode.PICK_LAST) {
                                    scope.launch { prefs.setChoiceMode(ModulePrefs.ChoiceMode.PICK_LAST) }
                                }
                                ChoiceChip("Верхняя", settings.choiceMode == ModulePrefs.ChoiceMode.PICK_FIRST) {
                                    scope.launch { prefs.setChoiceMode(ModulePrefs.ChoiceMode.PICK_FIRST) }
                                }
                                ChoiceChip("Пауза", settings.choiceMode == ModulePrefs.ChoiceMode.IGNORE) {
                                    scope.launch { prefs.setChoiceMode(ModulePrefs.ChoiceMode.IGNORE) }
                                }
                            }
                        }
                    }

                    // Collapsible Support / Log Export
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        TextButton(onClick = { showSupport = !showSupport }) {
                            Text(
                                if (showSupport) "Скрыть экспорт логов" else "Экспорт логов",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        AnimatedVisibility(visible = showSupport) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                OutlinedButton(
                                    onClick = onExportLogs,
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Сохранить .txt")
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
                        }
                    }

                    Spacer(Modifier.height(16.dp))
                }
            }
        }
    }
}

@Composable
private fun ModeButton(
    label: String,
    selected: Boolean,
    activeColor: Color,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    if (selected) {
        Button(
            onClick = onClick,
            enabled = enabled,
            modifier = modifier,
            colors = ButtonDefaults.buttonColors(
                containerColor = activeColor,
                contentColor = Color.White,
            ),
        ) {
            Text(label)
        }
    } else {
        OutlinedButton(
            onClick = onClick,
            enabled = enabled,
            modifier = modifier,
        ) {
            Text(label)
        }
    }
}

@Composable
private fun ChoiceChip(label: String, selected: Boolean, onClick: () -> Unit) {
    FilterChip(selected = selected, onClick = onClick, label = { Text(label) })
}

@Composable
private fun PermissionBanner(
    title: String,
    body: String,
    actionLabel: String,
    onAction: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
        ),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(body, style = MaterialTheme.typography.bodySmall)
            Button(onClick = onAction) { Text(actionLabel) }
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
