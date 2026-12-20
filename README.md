# Luxin Dialog Skip Module

Отдельный APK-модуль для **Luxin** (`io.github.d3tal.luxin`).

Автоматически нажимает кнопку продолжения в диалогах Genshin Impact через `AccessibilityService`.

Имеет **собственный плавающий оверлей** (кнопка ON/OFF), не зависит от оверлея Luxin.

---

## Идентификатор и протокол

| Ключ | Значение |
|------|----------|
| `applicationId` | `io.github.d3tal.luxin.module.dialogskip` |
| Module id | `dialog_skip` |
| Protocol | `1` |
| Type | `toggle` |

### Intent actions

| Action | Назначение |
|--------|------------|
| `io.github.d3tal.luxin.module.ACTION_MODULE` | Открыть настройки модуля |
| `io.github.d3tal.luxin.module.ACTION_TOGGLE` | Вкл/выкл (или `EXTRA_FORCE_STATE`) |
| `io.github.d3tal.luxin.module.ACTION_GET_STATUS` | Получить статус (`RESULT_OK` + extras) |
| `io.github.d3tal.luxin.module.ACTION_START_OVERLAY` | Показать плавающую кнопку |
| `io.github.d3tal.luxin.module.ACTION_STOP_OVERLAY` | Скрыть плавающую кнопку |

### Meta-data (читается Luxin через PackageManager)

```
luxin.module.id              = dialog_skip
luxin.module.protocol_version = 1
luxin.module.title           = Пропуск диалогов
luxin.module.short_title     = Skip
luxin.module.description     = ...
luxin.module.type            = toggle
luxin.module.supports_status = true
luxin.module.supports_overlay = true
```

**Luxin не должен хардкодить название «диалоги».**  
Он берёт `title` / `short_title` из meta-data и показывает их в своём UI.

### Status extras (ответ на `ACTION_GET_STATUS` / `ACTION_TOGGLE`)

```
luxin.extra.MODULE_ID
luxin.extra.ENABLED
luxin.extra.A11Y_ENABLED
luxin.extra.OVERLAY_VISIBLE
luxin.extra.LAST_CLICK_AT_MS
luxin.extra.STATUS_TEXT
```

---

## Что нужно добавить в основное приложение Luxin

Минимальный код — универсальный загрузчик модулей (без упоминания диалогов).

### 1. Модель

```kotlin
data class ExternalModule(
    val id: String,
    val title: String,
    val shortTitle: String?,
    val description: String?,
    val type: String,          // "toggle" | "action" | ...
    val supportsStatus: Boolean,
    val supportsOverlay: Boolean,
    val packageName: String,
    val activityName: String,
)
```

### 2. Discovery

```kotlin
fun discoverModules(context: Context): List<ExternalModule> {
    val intent = Intent("io.github.d3tal.luxin.module.ACTION_MODULE")
    val pm = context.packageManager
    val list = pm.queryIntentActivities(intent, PackageManager.GET_META_DATA)
    return list.mapNotNull { ri ->
        val meta = ri.activityInfo.metaData ?: return@mapNotNull null
        ExternalModule(
            id = meta.getString("luxin.module.id") ?: return@mapNotNull null,
            title = meta.getString("luxin.module.title") ?: "Модуль",
            shortTitle = meta.getString("luxin.module.short_title"),
            description = meta.getString("luxin.module.description"),
            type = meta.getString("luxin.module.type") ?: "action",
            supportsStatus = meta.getBoolean("luxin.module.supports_status", false),
            supportsOverlay = meta.getBoolean("luxin.module.supports_overlay", false),
            packageName = ri.activityInfo.packageName,
            activityName = ri.activityInfo.name,
        )
    }
}
```

### 3. Toggle

```kotlin
fun toggleModule(context: Context, module: ExternalModule, force: Boolean? = null) {
    val intent = Intent("io.github.d3tal.luxin.module.ACTION_TOGGLE").apply {
        setClassName(module.packageName, module.activityName)
        putExtra("luxin.extra.PROTOCOL_VERSION", 1)
        if (force != null) putExtra("luxin.extra.FORCE_STATE", force)
    }
    context.startActivity(intent)
}
```

### 4. В оверлее / настройках Luxin

```kotlin
modules.filter { it.type == "toggle" }.forEach { m ->
    // кнопка с текстом m.shortTitle ?: m.title
    // onClick → toggleModule(context, m)
}
```

Никакого `if (id == "dialog_skip")` в основном приложении не нужно.

---

## Использование модуля

1. Установить APK.
2. Открыть модуль → выдать **спец. возможности** (Accessibility).
3. Выдать **поверх других приложений** (для плавающей кнопки).
4. Нажать «Показать» оверлей или включить переключатель.
5. В игре: короткая кнопка ON/OFF, долгий тап — настройки.

### Детект

- По тексту кнопки (`Продолжить`, `Пропустить`, `Continue`, `Skip` …).
- Fallback: клик по настраиваемым координатам (по умолчанию ~88% × 92% экрана).

---

## Сборка

```bash
./gradlew :app:assembleDebug
```

APK: `app/build/outputs/apk/debug/app-debug.apk`

Для единой подписи с Luxin — те же env-секреты, что в wish-модуле  
(`LUXIN_KEYSTORE_*`).

---

## Важно

- Модуль **автоматизирует ввод**. Это противоречит принципу основного Luxin  
  («без автоматизации ввода»), поэтому вынесен в отдельный APK.
- Риск бана в Genshin Impact существует. Используйте на свой страх и риск.
- Работает только когда вы сами включили пропуск.
