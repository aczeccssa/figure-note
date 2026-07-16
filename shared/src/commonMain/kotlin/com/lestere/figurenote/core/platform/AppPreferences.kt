package com.lestere.figurenote.core.platform

import com.russhwolf.settings.Settings

enum class ThemePreference { System, Light, Dark }
enum class EditorMode { Source, Preview, Split }
enum class ListDensity { Comfortable, Compact }

class AppPreferences(
    private val settings: Settings,
) {
    var theme: ThemePreference
        get() = settings.getString(KEY_THEME, ThemePreference.System.name)
            .let { runCatching { ThemePreference.valueOf(it) }.getOrDefault(ThemePreference.System) }
        set(value) = settings.putString(KEY_THEME, value.name)

    var reducedMotion: Boolean
        get() = settings.getBoolean(KEY_REDUCED_MOTION, false)
        set(value) = settings.putBoolean(KEY_REDUCED_MOTION, value)

    var editorMode: EditorMode
        get() = settings.getString(KEY_EDITOR_MODE, EditorMode.Source.name)
            .let { runCatching { EditorMode.valueOf(it) }.getOrDefault(EditorMode.Source) }
        set(value) = settings.putString(KEY_EDITOR_MODE, value.name)

    var splitRatio: Float
        get() = settings.getFloat(KEY_SPLIT_RATIO, 0.5f).coerceIn(0.28f, 0.72f)
        set(value) = settings.putFloat(KEY_SPLIT_RATIO, value.coerceIn(0.28f, 0.72f))

    var lastTagFilter: String?
        get() = settings.getStringOrNull(KEY_TAG_FILTER)
        set(value) = if (value == null) settings.remove(KEY_TAG_FILTER) else {
            settings.putString(KEY_TAG_FILTER, value)
        }

    var listDensity: ListDensity
        get() = settings.getString(KEY_LIST_DENSITY, ListDensity.Comfortable.name)
            .let { runCatching { ListDensity.valueOf(it) }.getOrDefault(ListDensity.Comfortable) }
        set(value) = settings.putString(KEY_LIST_DENSITY, value.name)

    private companion object {
        const val KEY_THEME = "theme"
        const val KEY_REDUCED_MOTION = "reduced_motion"
        const val KEY_EDITOR_MODE = "editor_mode"
        const val KEY_SPLIT_RATIO = "split_ratio"
        const val KEY_TAG_FILTER = "tag_filter"
        const val KEY_LIST_DENSITY = "list_density"
    }
}

class MemorySettings : Settings {
    private val values = mutableMapOf<String, Any>()

    override val keys: Set<String> get() = values.keys
    override val size: Int get() = values.size
    override fun clear() = values.clear()
    override fun remove(key: String) { values.remove(key) }
    override fun hasKey(key: String): Boolean = key in values
    override fun putInt(key: String, value: Int) { values[key] = value }
    override fun getInt(key: String, defaultValue: Int): Int = values[key] as? Int ?: defaultValue
    override fun getIntOrNull(key: String): Int? = values[key] as? Int
    override fun putLong(key: String, value: Long) { values[key] = value }
    override fun getLong(key: String, defaultValue: Long): Long = values[key] as? Long ?: defaultValue
    override fun getLongOrNull(key: String): Long? = values[key] as? Long
    override fun putString(key: String, value: String) { values[key] = value }
    override fun getString(key: String, defaultValue: String): String = values[key] as? String ?: defaultValue
    override fun getStringOrNull(key: String): String? = values[key] as? String
    override fun putFloat(key: String, value: Float) { values[key] = value }
    override fun getFloat(key: String, defaultValue: Float): Float = values[key] as? Float ?: defaultValue
    override fun getFloatOrNull(key: String): Float? = values[key] as? Float
    override fun putDouble(key: String, value: Double) { values[key] = value }
    override fun getDouble(key: String, defaultValue: Double): Double = values[key] as? Double ?: defaultValue
    override fun getDoubleOrNull(key: String): Double? = values[key] as? Double
    override fun putBoolean(key: String, value: Boolean) { values[key] = value }
    override fun getBoolean(key: String, defaultValue: Boolean): Boolean = values[key] as? Boolean ?: defaultValue
    override fun getBooleanOrNull(key: String): Boolean? = values[key] as? Boolean
}
