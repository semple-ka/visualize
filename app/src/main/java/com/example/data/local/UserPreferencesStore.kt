package com.example.data.local

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.core.model.FormatPreset
import com.example.ui.theme.ThemePreference
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.studioDataStore by preferencesDataStore(name = "sonicforge_prefs")

enum class LanguagePreference(val tag: String) {
    SYSTEM("system"),
    ENGLISH("en"),
    INDONESIAN("in")
}

data class UserPreferences(
    val theme: ThemePreference = ThemePreference.DARK,
    val language: LanguagePreference = LanguagePreference.SYSTEM,
    val onboardingCompleted: Boolean = false,
    val latencyOffsetMs: Int = 0,
    val defaultFlashLimiterEnabled: Boolean = true,
    val defaultSafeAreaOverlay: Boolean = true,
    val defaultExportPreset: FormatPreset = FormatPreset.CANVAS
)

class UserPreferencesStore(private val context: Context) {

    private object Keys {
        val THEME = stringPreferencesKey("theme_pref")
        val LANGUAGE = stringPreferencesKey("lang_pref")
        val ONBOARDING_DONE = booleanPreferencesKey("onboarding_done")
        val LATENCY_OFFSET_MS = intPreferencesKey("latency_offset_ms")
        val DEFAULT_FLASH_LIMITER = booleanPreferencesKey("default_flash_limiter")
        val DEFAULT_SAFE_AREA = booleanPreferencesKey("default_safe_area")
        val DEFAULT_EXPORT_PRESET = stringPreferencesKey("default_export_preset")
    }

    val preferences: Flow<UserPreferences> = context.studioDataStore.data.map { prefs ->
        val theme = enumValues<ThemePreference>().firstOrNull { it.name == prefs[Keys.THEME] }
            ?: ThemePreference.DARK
        val lang = enumValues<LanguagePreference>().firstOrNull { it.tag == prefs[Keys.LANGUAGE] }
            ?: LanguagePreference.SYSTEM
        val preset = enumValues<FormatPreset>().firstOrNull { it.name == prefs[Keys.DEFAULT_EXPORT_PRESET] }
            ?: FormatPreset.CANVAS
        UserPreferences(
            theme = theme,
            language = lang,
            onboardingCompleted = prefs[Keys.ONBOARDING_DONE] ?: false,
            latencyOffsetMs = (prefs[Keys.LATENCY_OFFSET_MS] ?: 0).coerceIn(-200, 200),
            defaultFlashLimiterEnabled = prefs[Keys.DEFAULT_FLASH_LIMITER] ?: true,
            defaultSafeAreaOverlay = prefs[Keys.DEFAULT_SAFE_AREA] ?: true,
            defaultExportPreset = preset
        )
    }

    suspend fun setTheme(theme: ThemePreference) {
        context.studioDataStore.edit { it[Keys.THEME] = theme.name }
    }

    suspend fun setLanguage(lang: LanguagePreference) {
        context.studioDataStore.edit { it[Keys.LANGUAGE] = lang.tag }
    }

    suspend fun setOnboardingCompleted(done: Boolean) {
        context.studioDataStore.edit { it[Keys.ONBOARDING_DONE] = done }
    }

    suspend fun setLatencyOffsetMs(offsetMs: Int) {
        context.studioDataStore.edit { it[Keys.LATENCY_OFFSET_MS] = offsetMs.coerceIn(-200, 200) }
    }

    suspend fun setDefaultFlashLimiterEnabled(enabled: Boolean) {
        context.studioDataStore.edit { it[Keys.DEFAULT_FLASH_LIMITER] = enabled }
    }

    suspend fun setDefaultSafeAreaOverlay(enabled: Boolean) {
        context.studioDataStore.edit { it[Keys.DEFAULT_SAFE_AREA] = enabled }
    }

    suspend fun setDefaultExportPreset(preset: FormatPreset) {
        context.studioDataStore.edit { it[Keys.DEFAULT_EXPORT_PRESET] = preset.name }
    }
}
