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
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import io.github.d3tal.luxin.dialogskip.macro.MacroPreset
import io.github.d3tal.luxin.dialogskip.macro.MacroProgress
import io.github.d3tal.luxin.dialogskip.macro.MacroStep
import io.github.d3tal.luxin.dialogskip.macro.MacroStore
import io.github.d3tal.luxin.dialogskip.macro.ScreenSector
import io.github.d3tal.luxin.dialogskip.macro.SectorGroup
import io.github.d3tal.luxin.dialogskip.macro.SectorStore
import io.github.d3tal.luxin.dialogskip.macro.SectorVisualStyle
import io.github.d3tal.luxin.dialogskip.macro.StepType
import io.github.d3tal.luxin.dialogskip.shizuku.ShizukuRecorderController.ShizukuStatus
import java.util.UUID
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PresetsTabContent(
    presets: List<MacroPreset>,
    selectedPresetId: String?,
    sectors: List<ScreenSector>,
    a11yConnected: Boolean,
    overlayPermGranted: Boolean,
    macroProgress: MacroProgress?,
    shizukuStatus: ShizukuStatus,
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
) {
    var editingPresetId by remember { mutableStateOf<String?>(null) }
    var showSectorManager by remember { mutableStateOf(false) }
    var showAddSectorDialog by remember { mutableStateOf(false) }
    val editingPreset = presets.firstOrNull { it.id == editingPresetId }

    if (editingPreset != null) {
        PresetEditorView(
            preset = editingPreset,
            sectors = sectors,
            overlayPermGranted = overlayPermGranted,
            onBack = { editingPresetId = null },
            onUpdatePreset = { MacroStore.upsertPreset(it) },
            onLaunchStepPicker = { isSwipe -> onLaunchStepPicker(editingPreset.id, isSwipe) },
        )
        return
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (macroProgress != null) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = Color(0xFF33264D)),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(macroProgress.presetName, style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Шаг ${macroProgress.stepIndex}/${macroProgress.totalSteps} · ${macroProgress.stepLabel}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Button(
                        onClick = onStopPreset,
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFC62828), contentColor = Color.White),
                    ) {
                        Icon(Icons.Default.Stop, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Стоп")
                    }
                }
            }
        }

        // Live Recording (Shizuku) & In-Game Step Tester Card
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val shizukuText = when (shizukuStatus) {
                    ShizukuStatus.READY -> "Shizuku подключён — можно записывать касания и джойстик прямо во время игры"
                    ShizukuStatus.RECORDING -> "Идёт живая запись касаний..."
                    ShizukuStatus.NO_PERMISSION -> "Shizuku запущен — выдайте доступ Luxin Tap для живой записи"
                    ShizukuStatus.CONNECTING -> "Подключение к Shizuku..."
                    ShizukuStatus.UNAVAILABLE -> "Запустите Shizuku для живой записи пальцем; тестировать и править шаги в игре можно и без него"
                }
                Text("Запись и тест в игре", style = MaterialTheme.typography.titleMedium)
                Text(
                    shizukuText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = onLaunchInGameSteps,
                        enabled = overlayPermGranted,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Шаги в игре")
                    }
                    if (shizukuStatus == ShizukuStatus.NO_PERMISSION) {
                        Button(
                            onClick = onRequestShizukuPermission,
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFB58A3A), contentColor = Color.White),
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("Разрешить Shizuku")
                        }
                    } else {
                        Button(
                            onClick = onStartLiveRecord,
                            enabled = overlayPermGranted && shizukuStatus == ShizukuStatus.READY,
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFC62828), contentColor = Color.White),
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("● Записать")
                        }
                    }
                }
            }
        }

        // Screen Sectors Calibration & Custom Zone Card
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val calibratedCount = sectors.count { it.calibrated }
                Text("Разметка секторов", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Настроено: $calibratedCount из ${sectors.size}. Любой шаг пресета можно привязать к сектору — тогда координаты сами подстроятся под экран.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = onLaunchSectorMarkup,
                        enabled = overlayPermGranted,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Разметка в игре")
                    }
                    OutlinedButton(onClick = onAutoAdaptSectors) {
                        Text("Авто-подгон")
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = { showSectorManager = !showSectorManager }) {
                        Text(if (showSectorManager) "Скрыть список секторов" else "Сектора и свои зоны (${sectors.size})")
                    }
                    TextButton(onClick = { showAddSectorDialog = true }) {
                        Text("+ Свой сектор")
                    }
                }
                AnimatedVisibility(visible = showSectorManager) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        SectorGroup.entries.forEach { grp ->
                            val grpList = sectors.filter { it.group == grp }
                            if (grpList.isNotEmpty()) {
                                Text(
                                    grp.title,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                                grpList.forEach { sec ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            "${if (sec.calibrated) "✓ " else ""}${sec.name} (${(sec.cx * 100).roundToInt()}%, ${(sec.cy * 100).roundToInt()}%)",
                                            style = MaterialTheme.typography.bodySmall,
                                            modifier = Modifier.weight(1f),
                                        )
                                        if (sec.isCustom) {
                                            IconButton(
                                                onClick = { SectorStore.deleteCustomSector(sec.id) },
                                                modifier = Modifier.size(28.dp),
                                            ) {
                                                Icon(Icons.Default.DeleteOutline, contentDescription = "Удалить", modifier = Modifier.size(16.dp))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = {
                    val created = MacroPreset(
                        id = UUID.randomUUID().toString(),
                        name = "Пресет #${presets.size + 1}",
                        repeatRuns = 1,
                        steps = emptyList(),
                    )
                    MacroStore.upsertPreset(created)
                    MacroStore.selectPreset(created.id)
                    editingPresetId = created.id
                },
                modifier = Modifier.weight(1f),
            ) {
                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Новый пресет")
            }
            OutlinedButton(onClick = onImportPresetJson) {
                Text("Импорт")
            }
        }

        if (presets.isEmpty()) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Пресеты не созданы", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Создайте последовательность нажатий и свайпов или восстановите встроенный маршрут.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedButton(onClick = { MacroStore.restoreDefaultPreset() }) {
                        Text("Восстановить встроенный пресет")
                    }
                }
            }
        }

        presets.forEach { preset ->
            val isSelected = preset.id == (selectedPresetId ?: presets.firstOrNull()?.id)
            val isRunningThis = macroProgress?.presetId == preset.id
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = if (isSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                ),
                onClick = { MacroStore.selectPreset(preset.id) },
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(preset.name, style = MaterialTheme.typography.titleMedium)
                            val repeatText = if (preset.repeatRuns == 0) "цикл ∞" else "${preset.repeatRuns}×"
                            Text(
                                "${preset.steps.size} шагов · $repeatText",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Row {
                            IconButton(onClick = { onCopyPresetJson(preset) }) {
                                Icon(Icons.Default.ContentCopy, contentDescription = "Копировать", modifier = Modifier.size(18.dp))
                            }
                            IconButton(onClick = { MacroStore.deletePreset(preset.id) }) {
                                Icon(Icons.Default.DeleteOutline, contentDescription = "Удалить", modifier = Modifier.size(18.dp))
                            }
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (isRunningThis) {
                            Button(
                                onClick = onStopPreset,
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFC62828), contentColor = Color.White),
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(Icons.Default.Stop, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Стоп")
                            }
                        } else {
                            Button(
                                onClick = {
                                    MacroStore.selectPreset(preset.id)
                                    onRunPreset(preset)
                                },
                                enabled = a11yConnected && preset.steps.isNotEmpty(),
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF7E57C2), contentColor = Color.White),
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Запуск")
                            }
                        }
                        OutlinedButton(
                            onClick = {
                                MacroStore.selectPreset(preset.id)
                                editingPresetId = preset.id
                            },
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Шаги")
                        }
                    }
                }
            }
        }

        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            TextButton(onClick = { MacroStore.restoreDefaultPreset() }) {
                Text(
                    "Сбросить «Ежедневный маршрут»",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Spacer(Modifier.height(16.dp))
    }

    if (showAddSectorDialog) {
        AddCustomSectorDialog(
            onDismiss = { showAddSectorDialog = false },
            onCreate = { name, group, style ->
                SectorStore.addCustomSector(name = name, group = group, style = style)
                showAddSectorDialog = false
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AddCustomSectorDialog(
    onDismiss: () -> Unit,
    onCreate: (name: String, group: SectorGroup, style: SectorVisualStyle) -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var group by remember { mutableStateOf(SectorGroup.HUD) }
    var style by remember { mutableStateOf(SectorVisualStyle.BOX) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Новый сектор") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Название (например: Инвентарь)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text("Слой разметки", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    SectorGroup.entries.forEach { g ->
                        FilterChip(
                            selected = group == g,
                            onClick = { group = g },
                            label = { Text(g.title) },
                        )
                    }
                }
                Text("Тип элемента", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(
                        SectorVisualStyle.BOX to "Кнопка",
                        SectorVisualStyle.SLIDER_V to "Слайдер",
                    ).forEach { (st, title) ->
                        FilterChip(
                            selected = style == st,
                            onClick = { style = st },
                            label = { Text(title) },
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = { onCreate(name, group, style) }) {
                Text("Создать")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Отмена") }
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PresetEditorView(
    preset: MacroPreset,
    sectors: List<ScreenSector>,
    overlayPermGranted: Boolean,
    onBack: () -> Unit,
    onUpdatePreset: (MacroPreset) -> Unit,
    onLaunchStepPicker: (isSwipe: Boolean) -> Unit,
) {
    var nameText by remember(preset.id) { mutableStateOf(preset.name) }
    var editingStep by remember { mutableStateOf<MacroStep?>(null) }
    var showAddBySectorDialog by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Назад")
            }
            Text("Редактор пресета", style = MaterialTheme.typography.titleMedium)
        }

        OutlinedTextField(
            value = nameText,
            onValueChange = {
                nameText = it
                onUpdatePreset(preset.copy(name = it.ifBlank { "Пресет" }))
            },
            label = { Text("Название") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )

        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Повторы последовательности", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(1 to "1×", 2 to "2×", 5 to "5×", 0 to "∞").forEach { (runs, label) ->
                    FilterChip(
                        selected = preset.repeatRuns == runs,
                        onClick = { onUpdatePreset(preset.copy(repeatRuns = runs)) },
                        label = { Text(label) },
                    )
                }
            }
        }

        // Visual on-screen picker buttons
        if (overlayPermGranted) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Указать точку на экране", style = MaterialTheme.typography.titleSmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { onLaunchStepPicker(false) },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("+ Тап на экране")
                        }
                        Button(
                            onClick = { onLaunchStepPicker(true) },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("+ Свайп на экране")
                        }
                    }
                }
            }
        }

        // Quick-add step buttons (including direct binding to a Sector!)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { showAddBySectorDialog = true }) {
                Text("+ По сектору")
            }
            OutlinedButton(onClick = {
                val step = MacroStep(label = "Нажатие #${preset.steps.size + 1}", type = StepType.TAP)
                onUpdatePreset(preset.copy(steps = preset.steps + step))
                editingStep = step
            }) { Text("+ Тап") }
            OutlinedButton(onClick = {
                val step = MacroStep(
                    label = "Свайп #${preset.steps.size + 1}",
                    type = StepType.SWIPE,
                    x1 = 0.25f, y1 = 0.70f, x2 = 0.25f, y2 = 0.50f,
                    durationMs = 250, holdEndMs = 0,
                )
                onUpdatePreset(preset.copy(steps = preset.steps + step))
                editingStep = step
            }) { Text("+ Свайп") }
            OutlinedButton(onClick = {
                val step = MacroStep(label = "Удержание #${preset.steps.size + 1}", type = StepType.HOLD, durationMs = 800)
                onUpdatePreset(preset.copy(steps = preset.steps + step))
                editingStep = step
            }) { Text("+ Удерж.") }
            OutlinedButton(onClick = {
                val step = MacroStep(
                    label = "Зум #${preset.steps.size + 1}",
                    type = StepType.PINCH,
                    x1 = 0.50f, y1 = 0.50f, x2 = 0.065f, y2 = 0.250f,
                    durationMs = 420, delayAfterMs = 550,
                )
                onUpdatePreset(preset.copy(steps = preset.steps + step))
                editingStep = step
            }) { Text("+ Зум") }
            OutlinedButton(onClick = {
                val step = MacroStep(label = "Пауза", type = StepType.WAIT, durationMs = 1500, delayAfterMs = 0)
                onUpdatePreset(preset.copy(steps = preset.steps + step))
                editingStep = step
            }) { Text("+ Пауза") }
        }

        Text(
            "Шаги (${preset.steps.size})",
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        preset.steps.forEachIndexed { idx, step ->
            Card(
                modifier = Modifier.fillMaxWidth(),
                onClick = { editingStep = step },
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        val typeTitle = when (step.type) {
                            StepType.TAP -> if (step.repeatCount > 1) "Тап ×${step.repeatCount}" else "Тап"
                            StepType.HOLD -> "Удержание"
                            StepType.PINCH -> if (step.repeatCount > 1) "Зум ×${step.repeatCount}" else "Зум (2 пальца)"
                            StepType.SWIPE -> when {
                                step.extraSegments.isNotEmpty() || step.overlayTaps.isNotEmpty() -> "Маршрут"
                                step.holdEndMs > 0 -> "Свайп+удерж."
                                else -> "Свайп"
                            }
                            StepType.WAIT -> "Пауза"
                        }
                        Text(
                            "${idx + 1}. ${step.label.ifBlank { typeTitle }}",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        val sector = step.sectorId?.let { id -> sectors.firstOrNull { it.id == id } }
                        val desc = when (step.type) {
                            StepType.WAIT -> "${step.durationMs} мс"
                            StepType.TAP -> buildString {
                                append(typeTitle)
                                if (sector != null) append(" · сектор «${sector.name}»")
                                else append(" (${(step.x1 * 100).roundToInt()}%, ${(step.y1 * 100).roundToInt()}%)")
                                append(" · пауза ${step.delayAfterMs} мс")
                            }
                            StepType.HOLD -> buildString {
                                append("Удерж. ${step.durationMs} мс")
                                if (sector != null) append(" · сектор «${sector.name}»")
                                else append(" (${(step.x1 * 100).roundToInt()}%, ${(step.y1 * 100).roundToInt()}%)")
                                append(" · пауза ${step.delayAfterMs} мс")
                            }
                            StepType.PINCH -> buildString {
                                append(typeTitle)
                                if (sector != null) append(" · сектор «${sector.name}»")
                                append(" · ${step.durationMs} мс · пауза ${step.delayAfterMs} мс")
                            }
                            StepType.SWIPE -> buildString {
                                if (sector != null) {
                                    append("Сектор «${sector.name}»")
                                } else {
                                    append("(${(step.x1 * 100).roundToInt()}%,${(step.y1 * 100).roundToInt()}%)→(${(step.x2 * 100).roundToInt()}%,${(step.y2 * 100).roundToInt()}%)")
                                }
                                if (step.extraSegments.isNotEmpty()) {
                                    append(" · всего ${step.totalGestureDurationMs()} мс")
                                } else if (step.holdEndMs > 0) {
                                    append(" · удерж. ${step.holdEndMs} мс")
                                }
                                if (step.overlayTaps.isNotEmpty()) {
                                    append(" · +${step.overlayTaps.size} наж.")
                                }
                                append(" · пауза ${step.delayAfterMs} мс")
                            }
                        }
                        Text(desc, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (idx > 0) {
                        IconButton(onClick = {
                            val list = preset.steps.toMutableList()
                            val tmp = list[idx - 1]
                            list[idx - 1] = list[idx]
                            list[idx] = tmp
                            onUpdatePreset(preset.copy(steps = list))
                        }, modifier = Modifier.size(34.dp)) {
                            Icon(Icons.Default.ArrowUpward, contentDescription = "Вверх", modifier = Modifier.size(16.dp))
                        }
                    }
                    if (idx < preset.steps.lastIndex) {
                        IconButton(onClick = {
                            val list = preset.steps.toMutableList()
                            val tmp = list[idx + 1]
                            list[idx + 1] = list[idx]
                            list[idx] = tmp
                            onUpdatePreset(preset.copy(steps = list))
                        }, modifier = Modifier.size(34.dp)) {
                            Icon(Icons.Default.ArrowDownward, contentDescription = "Вниз", modifier = Modifier.size(16.dp))
                        }
                    }
                    IconButton(onClick = {
                        onUpdatePreset(preset.copy(steps = preset.steps.filterNot { it.id == step.id }))
                    }, modifier = Modifier.size(34.dp)) {
                        Icon(Icons.Default.DeleteOutline, contentDescription = "Удалить", modifier = Modifier.size(16.dp))
                    }
                }
            }
        }

        Spacer(Modifier.height(20.dp))
    }

    if (showAddBySectorDialog) {
        PickSectorForNewStepDialog(
            sectors = sectors,
            onDismiss = { showAddBySectorDialog = false },
            onSelect = { sector ->
                val step = createStepForSector(sector)
                onUpdatePreset(preset.copy(steps = preset.steps + step))
                showAddBySectorDialog = false
                editingStep = step
            },
        )
    }

    editingStep?.let { step ->
        StepEditDialog(
            step = step,
            sectors = sectors,
            onDismiss = { editingStep = null },
            onSave = { updated ->
                val list = preset.steps.map { if (it.id == updated.id) updated else it }
                onUpdatePreset(preset.copy(steps = list))
                editingStep = null
            },
        )
    }
}

private fun createStepForSector(sector: ScreenSector): MacroStep = when (sector.style) {
    SectorVisualStyle.SLIDER_V -> MacroStep(
        label = sector.name,
        type = StepType.SWIPE,
        x1 = sector.cx,
        y1 = (sector.cy + sector.h * 0.25f).coerceIn(0.02f, 0.98f),
        x2 = sector.cx,
        y2 = (sector.cy - sector.h * 0.36f).coerceIn(0.02f, 0.98f),
        durationMs = 380,
        holdEndMs = 0,
        delayAfterMs = 700,
        sectorId = sector.id,
    )
    SectorVisualStyle.JOYSTICK -> MacroStep(
        label = "Идти вперёд",
        type = StepType.SWIPE,
        x1 = sector.cx,
        y1 = sector.cy,
        x2 = sector.cx,
        y2 = (sector.cy - 0.13f).coerceIn(0.02f, 0.98f),
        durationMs = 120,
        holdEndMs = 2000,
        delayAfterMs = 300,
        sectorId = sector.id,
    )
    SectorVisualStyle.PINCH_ZONE -> MacroStep(
        label = sector.name,
        type = StepType.PINCH,
        x1 = sector.cx,
        y1 = sector.cy,
        x2 = 0.065f,
        y2 = 0.250f,
        durationMs = 420,
        delayAfterMs = 550,
        repeatCount = 2,
        sectorId = sector.id,
    )
    SectorVisualStyle.BOX -> MacroStep(
        label = sector.name,
        type = StepType.TAP,
        x1 = sector.cx,
        y1 = sector.cy,
        durationMs = 45,
        delayAfterMs = 700,
        sectorId = sector.id,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PickSectorForNewStepDialog(
    sectors: List<ScreenSector>,
    onDismiss: () -> Unit,
    onSelect: (ScreenSector) -> Unit,
) {
    var activeGroup by remember { mutableStateOf(SectorGroup.HUD) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Выберите сектор") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    SectorGroup.entries.forEach { g ->
                        FilterChip(
                            selected = activeGroup == g,
                            onClick = { activeGroup = g },
                            label = { Text(g.title) },
                        )
                    }
                }
                val list = sectors.filter { it.group == activeGroup }
                list.forEach { sec ->
                    OutlinedButton(
                        onClick = { onSelect(sec) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        val suffix = when (sec.style) {
                            SectorVisualStyle.SLIDER_V -> " (слайдер)"
                            SectorVisualStyle.JOYSTICK -> " (ходьба)"
                            SectorVisualStyle.PINCH_ZONE -> " (зум)"
                            SectorVisualStyle.BOX -> ""
                        }
                        Text("${sec.name}$suffix")
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Отмена") }
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StepEditDialog(
    step: MacroStep,
    sectors: List<ScreenSector>,
    onDismiss: () -> Unit,
    onSave: (MacroStep) -> Unit,
) {
    var label by remember(step.id) { mutableStateOf(step.label) }
    var type by remember(step.id) { mutableStateOf(step.type) }
    var x1 by remember(step.id) { mutableFloatStateOf(step.x1) }
    var y1 by remember(step.id) { mutableFloatStateOf(step.y1) }
    var x2 by remember(step.id) { mutableFloatStateOf(step.x2) }
    var y2 by remember(step.id) { mutableFloatStateOf(step.y2) }
    var durationMs by remember(step.id) { mutableIntStateOf(step.durationMs) }
    var holdEndMs by remember(step.id) { mutableIntStateOf(step.holdEndMs) }
    var delayAfterMs by remember(step.id) { mutableIntStateOf(step.delayAfterMs) }
    var repeatCount by remember(step.id) { mutableIntStateOf(step.repeatCount) }
    var sectorId by remember(step.id) { mutableStateOf(step.sectorId) }
    var pickerGroup by remember(step.id) {
        mutableStateOf(
            sectors.firstOrNull { it.id == step.sectorId }?.group ?: SectorGroup.HUD,
        )
    }

    val linkedSector = sectorId?.let { id -> sectors.firstOrNull { it.id == id } }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Настройка шага") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it },
                    label = { Text("Название шага") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                Text("Тип действия", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(
                        StepType.TAP to "Тап",
                        StepType.HOLD to "Удерж.",
                        StepType.SWIPE to "Свайп",
                        StepType.PINCH to "Зум",
                        StepType.WAIT to "Пауза",
                    ).forEach { (t, title) ->
                        FilterChip(
                            selected = type == t,
                            onClick = {
                                type = t
                                if (t == StepType.WAIT) {
                                    sectorId = null
                                    if (durationMs < 200) durationMs = 1000
                                }
                                if (t == StepType.SWIPE && durationMs < 80) durationMs = 250
                                if (t == StepType.PINCH) {
                                    if (durationMs < 200) durationMs = 420
                                    if (x2 > 0.30f || y2 <= x2) {
                                        x2 = 0.065f
                                        y2 = 0.250f
                                    }
                                }
                                if (t == StepType.HOLD && durationMs < 200) durationMs = 800
                                if (t == StepType.TAP && durationMs > 200) durationMs = 45
                            },
                            label = { Text(title) },
                        )
                    }
                }

                // Clear mode toggle: Bind to Sector vs Manual Coordinates
                if (type != StepType.WAIT) {
                    Text("Куда направлено действие", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = linkedSector != null,
                            onClick = {
                                if (sectorId == null) {
                                    val fallback = sectors.firstOrNull { it.group == pickerGroup } ?: sectors.firstOrNull()
                                    if (fallback != null) {
                                        sectorId = fallback.id
                                        x1 = fallback.cx
                                        y1 = fallback.cy
                                    }
                                }
                            },
                            label = { Text("По сектору") },
                        )
                        FilterChip(
                            selected = linkedSector == null,
                            onClick = { sectorId = null },
                            label = { Text("Свои координаты") },
                        )
                    }

                    if (linkedSector != null) {
                        // Layer & sector selector
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            SectorGroup.entries.forEach { g ->
                                FilterChip(
                                    selected = pickerGroup == g,
                                    onClick = { pickerGroup = g },
                                    label = { Text(g.title) },
                                )
                            }
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            sectors.filter { it.group == pickerGroup }.forEach { sec ->
                                FilterChip(
                                    selected = sec.id == sectorId,
                                    onClick = {
                                        sectorId = sec.id
                                        x1 = sec.cx
                                        y1 = sec.cy
                                        if (sec.style == SectorVisualStyle.SLIDER_V && type == StepType.SWIPE) {
                                            x2 = sec.cx
                                            y2 = (sec.cy - sec.h * 0.36f).coerceIn(0.02f, 0.98f)
                                        } else if (sec.style == SectorVisualStyle.JOYSTICK && type == StepType.SWIPE) {
                                            x2 = sec.cx
                                            y2 = (sec.cy - 0.13f).coerceIn(0.02f, 0.98f)
                                            if (holdEndMs == 0) holdEndMs = 2000
                                        }
                                    },
                                    label = { Text(sec.name) },
                                )
                            }
                        }

                        // Plain-Russian explanation instead of raw A/B coordinates!
                        val explanation = when {
                            type == StepType.SWIPE && linkedSector.style == SectorVisualStyle.SLIDER_V ->
                                "Найдёт иконку бегунка на «${linkedSector.name}» и проведёт вверх до максимума."
                            type == StepType.SWIPE && linkedSector.style == SectorVisualStyle.JOYSTICK ->
                                "Старт автоматически из центра «${linkedSector.name}». Выберите направление и время ходьбы ниже."
                            type == StepType.PINCH ->
                                "2-пальцевый зум по центру «${linkedSector.name}»."
                            else ->
                                "Координаты берутся из сектора «${linkedSector.name}» (${(linkedSector.cx * 100).roundToInt()}%, ${(linkedSector.cy * 100).roundToInt()}%). Подвинуть его можно в «Разметке в игре»."
                        }
                        Text(
                            explanation,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                        )

                        // Direction selector for Slider or Joystick (zero raw A/B math!)
                        if (type == StepType.SWIPE && linkedSector.style == SectorVisualStyle.SLIDER_V) {
                            val swipeUp = y2 <= y1
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilterChip(
                                    selected = swipeUp,
                                    onClick = {
                                        y1 = (linkedSector.cy + linkedSector.h * 0.25f).coerceIn(0.02f, 0.98f)
                                        y2 = (linkedSector.cy - linkedSector.h * 0.36f).coerceIn(0.02f, 0.98f)
                                    },
                                    label = { Text("↑ Приблизить") },
                                )
                                FilterChip(
                                    selected = !swipeUp,
                                    onClick = {
                                        y1 = (linkedSector.cy - linkedSector.h * 0.25f).coerceIn(0.02f, 0.98f)
                                        y2 = (linkedSector.cy + linkedSector.h * 0.36f).coerceIn(0.02f, 0.98f)
                                    },
                                    label = { Text("↓ Отдалить") },
                                )
                            }
                        } else if (type == StepType.SWIPE && linkedSector.style == SectorVisualStyle.JOYSTICK) {
                            Text("Направление движения", style = MaterialTheme.typography.bodySmall)
                            val dirs = listOf(
                                Triple("↑ Вперёд", 0.00f, -0.13f),
                                Triple("↖ Влево-вперёд", -0.06f, -0.10f),
                                Triple("↗ Вправо-вперёд", 0.06f, -0.10f),
                                Triple("← Влево", -0.07f, 0.00f),
                                Triple("→ Вправо", 0.07f, 0.00f),
                                Triple("↓ Назад", 0.00f, 0.13f),
                            )
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                dirs.forEach { (dirLabel, dx, dy) ->
                                    val isCur = kotlin.math.abs((x2 - x1) - dx) < 0.025f && kotlin.math.abs((y2 - y1) - dy) < 0.035f
                                    FilterChip(
                                        selected = isCur,
                                        onClick = {
                                            x1 = linkedSector.cx
                                            y1 = linkedSector.cy
                                            x2 = (linkedSector.cx + dx).coerceIn(0.02f, 0.98f)
                                            y2 = (linkedSector.cy + dy).coerceIn(0.02f, 0.98f)
                                        },
                                        label = { Text(dirLabel) },
                                    )
                                }
                            }
                            Text("Время удержания (ходьбы): $holdEndMs мс", style = MaterialTheme.typography.bodySmall)
                            Slider(
                                value = holdEndMs.coerceIn(0, 10_000).toFloat(),
                                onValueChange = { holdEndMs = (it / 100f).roundToInt() * 100 },
                                valueRange = 0f..10_000f,
                            )
                        } else if (type == StepType.SWIPE) {
                            // SWIPE attached to a normal BOX sector -> show end point clearly
                            Text("Куда провести от сектора: X ${(x2 * 100).roundToInt()}% · Y ${(y2 * 100).roundToInt()}%", style = MaterialTheme.typography.bodySmall)
                            Slider(value = x2, onValueChange = { x2 = it }, valueRange = 0.02f..0.98f)
                            Slider(value = y2, onValueChange = { y2 = it }, valueRange = 0.02f..0.98f)
                            Text("Удержание в конце: $holdEndMs мс", style = MaterialTheme.typography.bodySmall)
                            Slider(
                                value = holdEndMs.coerceIn(0, 10_000).toFloat(),
                                onValueChange = { holdEndMs = (it / 100f).roundToInt() * 100 },
                                valueRange = 0f..10_000f,
                            )
                        }
                    } else {
                        // Manual coordinate mode with plain Russian labels
                        val point1Title = when (type) {
                            StepType.SWIPE -> "Начало свайпа (откуда вести): X ${(x1 * 100).roundToInt()}% · Y ${(y1 * 100).roundToInt()}%"
                            StepType.PINCH -> "Центр зума: X ${(x1 * 100).roundToInt()}% · Y ${(y1 * 100).roundToInt()}%"
                            else -> "Куда нажать: X ${(x1 * 100).roundToInt()}% · Y ${(y1 * 100).roundToInt()}%"
                        }
                        Text(point1Title, style = MaterialTheme.typography.bodySmall)
                        Slider(value = x1, onValueChange = { x1 = it }, valueRange = 0.02f..0.98f)
                        Slider(value = y1, onValueChange = { y1 = it }, valueRange = 0.02f..0.98f)

                        if (type == StepType.SWIPE) {
                            Text("Конец свайпа (куда вести): X ${(x2 * 100).roundToInt()}% · Y ${(y2 * 100).roundToInt()}%", style = MaterialTheme.typography.bodySmall)
                            Slider(value = x2, onValueChange = { x2 = it }, valueRange = 0.02f..0.98f)
                            Slider(value = y2, onValueChange = { y2 = it }, valueRange = 0.02f..0.98f)

                            Text("Удержание пальца в конце (ходьба): $holdEndMs мс", style = MaterialTheme.typography.bodySmall)
                            Slider(
                                value = holdEndMs.coerceIn(0, 10_000).toFloat(),
                                onValueChange = { holdEndMs = (it / 100f).roundToInt() * 100 },
                                valueRange = 0f..10_000f,
                            )
                        }
                    }
                }

                if (type == StepType.PINCH) {
                    Text("Сила приближения: ${(x2 * 100).roundToInt()}% → ${(y2 * 100).roundToInt()}%", style = MaterialTheme.typography.bodySmall)
                    Slider(value = y2.coerceIn(0.10f, 0.38f), onValueChange = { y2 = it }, valueRange = 0.10f..0.38f)
                }

                if (type == StepType.HOLD || type == StepType.SWIPE || type == StepType.PINCH || type == StepType.WAIT) {
                    val maxDur = if (type == StepType.WAIT) 15_000f else 10_000f
                    val durLabel = when (type) {
                        StepType.WAIT -> "Длительность паузы"
                        StepType.SWIPE -> "Скорость свайпа"
                        else -> "Длительность"
                    }
                    Text("$durLabel: $durationMs мс", style = MaterialTheme.typography.bodySmall)
                    Slider(
                        value = durationMs.coerceIn(50, maxDur.toInt()).toFloat(),
                        onValueChange = { durationMs = ((it / 50f).roundToInt() * 50).coerceAtLeast(50) },
                        valueRange = 50f..maxDur,
                    )
                }

                if (type != StepType.WAIT) {
                    Text("Пауза после шага: $delayAfterMs мс", style = MaterialTheme.typography.bodySmall)
                    Slider(
                        value = delayAfterMs.coerceIn(0, 8000).toFloat(),
                        onValueChange = { delayAfterMs = (it / 50f).roundToInt() * 50 },
                        valueRange = 0f..8000f,
                    )
                    Text("Повторов шага: $repeatCount", style = MaterialTheme.typography.bodySmall)
                    Slider(
                        value = repeatCount.coerceIn(1, 10).toFloat(),
                        onValueChange = { repeatCount = it.roundToInt().coerceIn(1, 10) },
                        valueRange = 1f..10f,
                        steps = 8,
                    )
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                onSave(
                    step.copy(
                        label = label.trim(),
                        type = type,
                        x1 = x1,
                        y1 = y1,
                        x2 = x2,
                        y2 = y2,
                        durationMs = durationMs,
                        holdEndMs = if (type == StepType.SWIPE) holdEndMs else 0,
                        delayAfterMs = if (type == StepType.WAIT) 0 else delayAfterMs,
                        repeatCount = if (type == StepType.WAIT) 1 else repeatCount,
                        sectorId = if (type == StepType.WAIT) null else sectorId,
                    ),
                )
            }) { Text("Сохранить") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Отмена") }
        },
    )
}
