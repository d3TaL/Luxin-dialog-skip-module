package io.github.d3tal.luxin.dialogskip.contract

/**
 * Shared Intent contract between Luxin main app and external modules.
 * Main app must not hardcode module-specific names — only these keys.
 */
object LuxinModuleContract {

    // ---- Discovery / actions ----
    const val ACTION_MODULE = "io.github.d3tal.luxin.module.ACTION_MODULE"
    const val ACTION_TOGGLE = "io.github.d3tal.luxin.module.ACTION_TOGGLE"
    const val ACTION_GET_STATUS = "io.github.d3tal.luxin.module.ACTION_GET_STATUS"
    const val ACTION_START_OVERLAY = "io.github.d3tal.luxin.module.ACTION_START_OVERLAY"
    const val ACTION_STOP_OVERLAY = "io.github.d3tal.luxin.module.ACTION_STOP_OVERLAY"

    // ---- Meta-data keys (read by Luxin via PackageManager) ----
    const val META_ID = "luxin.module.id"
    const val META_PROTOCOL_VERSION = "luxin.module.protocol_version"
    const val META_TITLE = "luxin.module.title"
    const val META_SHORT_TITLE = "luxin.module.short_title"
    const val META_DESCRIPTION = "luxin.module.description"
    const val META_TYPE = "luxin.module.type"                 // "toggle" | "action" | "settings"
    const val META_SUPPORTS_STATUS = "luxin.module.supports_status"
    const val META_SUPPORTS_OVERLAY = "luxin.module.supports_overlay"

    // ---- Extras (request) ----
    const val EXTRA_PROTOCOL_VERSION = "luxin.extra.PROTOCOL_VERSION"
    const val EXTRA_DARK_THEME = "luxin.extra.DARK_THEME"
    const val EXTRA_FORCE_STATE = "luxin.extra.FORCE_STATE"   // Boolean? null = toggle

    // ---- Extras (response / status) ----
    const val EXTRA_MODULE_ID = "luxin.extra.MODULE_ID"
    const val EXTRA_ENABLED = "luxin.extra.ENABLED"
    const val EXTRA_A11Y_ENABLED = "luxin.extra.A11Y_ENABLED"
    const val EXTRA_OVERLAY_VISIBLE = "luxin.extra.OVERLAY_VISIBLE"
    const val EXTRA_LAST_CLICK_AT_MS = "luxin.extra.LAST_CLICK_AT_MS"
    const val EXTRA_STATUS_TEXT = "luxin.extra.STATUS_TEXT"

    const val PROTOCOL_VERSION = 1
    const val MODULE_ID = "dialog_skip"
}
