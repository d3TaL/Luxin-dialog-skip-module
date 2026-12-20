# Интеграция в основное приложение Luxin

Код ниже **не содержит** слов «диалог», «skip», «continue».  
Luxin работает только с абстрактными внешними модулями.

---

## 1. Файл `ExternalModule.kt` (новый)

```kotlin
package io.github.d3tal.luxin.module

data class ExternalModule(
    val id: String,
    val title: String,
    val shortTitle: String?,
    val description: String?,
    val type: String,                 // "toggle" | "action" | "settings"
    val supportsStatus: Boolean,
    val supportsOverlay: Boolean,
    val packageName: String,
    val activityName: String,
    val protocolVersion: Int,
)
```

---

## 2. Файл `ModuleDiscovery.kt` (новый)

```kotlin
package io.github.d3tal.luxin.module

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle

object ModuleDiscovery {

    const val ACTION_MODULE = "io.github.d3tal.luxin.module.ACTION_MODULE"
    const val ACTION_TOGGLE = "io.github.d3tal.luxin.module.ACTION_TOGGLE"
    const val ACTION_GET_STATUS = "io.github.d3tal.luxin.module.ACTION_GET_STATUS"
    const val ACTION_START_OVERLAY = "io.github.d3tal.luxin.module.ACTION_START_OVERLAY"
    const val ACTION_STOP_OVERLAY = "io.github.d3tal.luxin.module.ACTION_STOP_OVERLAY"

    fun discover(context: Context): List<ExternalModule> {
        val intent = Intent(ACTION_MODULE)
        val flags = PackageManager.GET_META_DATA
        val resolveInfos = context.packageManager.queryIntentActivities(intent, flags)

        return resolveInfos.mapNotNull { ri ->
            val meta: Bundle = ri.activityInfo.metaData ?: return@mapNotNull null
            val id = meta.getString("luxin.module.id") ?: return@mapNotNull null
            ExternalModule(
                id = id,
                title = meta.getString("luxin.module.title") ?: id,
                shortTitle = meta.getString("luxin.module.short_title"),
                description = meta.getString("luxin.module.description"),
                type = meta.getString("luxin.module.type") ?: "action",
                supportsStatus = meta.getBoolean("luxin.module.supports_status", false),
                supportsOverlay = meta.getBoolean("luxin.module.supports_overlay", false),
                packageName = ri.activityInfo.packageName,
                activityName = ri.activityInfo.name,
                protocolVersion = meta.getInt("luxin.module.protocol_version", 1),
            )
        }
    }

    fun openSettings(context: Context, module: ExternalModule) {
        val intent = Intent(ACTION_MODULE).apply {
            setClassName(module.packageName, module.activityName)
            putExtra("luxin.extra.PROTOCOL_VERSION", 1)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    fun toggle(context: Context, module: ExternalModule, force: Boolean? = null) {
        val intent = Intent(ACTION_TOGGLE).apply {
            setClassName(module.packageName, module.activityName)
            putExtra("luxin.extra.PROTOCOL_VERSION", 1)
            if (force != null) putExtra("luxin.extra.FORCE_STATE", force)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    fun startOverlay(context: Context, module: ExternalModule) {
        val intent = Intent(ACTION_START_OVERLAY).apply {
            setClassName(module.packageName, module.activityName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}
```

---

## 3. Где вызывать в UI Luxin

### В настройках приложения

```kotlin
val modules = remember { ModuleDiscovery.discover(context) }

modules.forEach { m ->
    ListItem(
        headlineContent = { Text(m.title) },
        supportingContent = { m.description?.let { Text(it) } },
        trailingContent = {
            if (m.type == "toggle") {
                // Можно показать Switch, если предварительно запросили статус
                IconButton(onClick = { ModuleDiscovery.toggle(context, m) }) {
                    Icon(Icons.Default.PowerSettingsNew, contentDescription = null)
                }
            }
            IconButton(onClick = { ModuleDiscovery.openSettings(context, m) }) {
                Icon(Icons.Default.Settings, contentDescription = null)
            }
        }
    )
}
```

### В игровом оверлее Luxin (опционально)

Если хотите кнопку прямо в HUD Luxin:

```kotlin
modules.filter { it.type == "toggle" }.forEach { m ->
    OverlayButton(
        label = m.shortTitle ?: m.title.take(6),
        onClick = { ModuleDiscovery.toggle(context, m) }
    )
}
```

Текст кнопки приходит из модуля (`short_title` = `"Skip"`),  
в коде Luxin нет ни слова про диалоги.

---

## 4. queries в AndroidManifest Luxin

Чтобы `queryIntentActivities` видел модуль на Android 11+:

```xml
<queries>
    <!-- уже есть для wish -->
    <package android:name="io.github.d3tal.luxin.module.wish" />
    <!-- добавить -->
    <package android:name="io.github.d3tal.luxin.module.dialogskip" />
    <intent>
        <action android:name="io.github.d3tal.luxin.module.ACTION_MODULE" />
    </intent>
</queries>
```

---

## 5. Готово

После установки APK модуля он автоматически появится в списке,  
который возвращает `ModuleDiscovery.discover()`.

Никаких `when (id) { "dialog_skip" -> ... }` в основном приложении не требуется.
