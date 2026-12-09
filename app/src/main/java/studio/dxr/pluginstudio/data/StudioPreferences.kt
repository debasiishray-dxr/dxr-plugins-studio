package studio.dxr.pluginstudio.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import studio.dxr.pluginstudio.model.StudioSettings
import studio.dxr.pluginstudio.ui.responsive.ScreenModePreset
import studio.dxr.pluginstudio.ui.responsive.UiScaleOptions

private val Context.studioDataStore: DataStore<Preferences> by preferencesDataStore(name = "dxr_studio_prefs")

class StudioPreferences(private val context: Context) {

    private object Keys {
        val MASTER_VOLUME = floatPreferencesKey("master_volume")
        val SAMPLE_RATE = intPreferencesKey("sample_rate")
        val BUFFER_FRAMES = intPreferencesKey("buffer_frames")
        val METRONOME_ENABLED = booleanPreferencesKey("metronome_enabled")
        val METRONOME_VOLUME = floatPreferencesKey("metronome_volume")
        val DEFAULT_OCTAVE = intPreferencesKey("default_octave")
        val SHOW_KEY_LABELS = booleanPreferencesKey("show_key_labels")
        val PAUSE_IN_BACKGROUND = booleanPreferencesKey("pause_in_background")
        val RECENT_INSTRUMENTS = stringPreferencesKey("recent_instruments")
        val LAST_OPENED_PROJECT_ID = stringPreferencesKey("last_opened_project_id")
        val SCREEN_MODE_PRESET = stringPreferencesKey("screen_mode_preset")
        val UI_SCALE_PERCENT = intPreferencesKey("ui_scale_percent")
    }

    val settingsFlow: Flow<StudioSettings> = context.studioDataStore.data.map { prefs ->
        StudioSettings(
            masterVolume = prefs[Keys.MASTER_VOLUME] ?: 0.85f,
            sampleRate = prefs[Keys.SAMPLE_RATE] ?: 44100,
            bufferFrames = prefs[Keys.BUFFER_FRAMES] ?: 512,
            metronomeEnabled = prefs[Keys.METRONOME_ENABLED] ?: false,
            metronomeVolume = prefs[Keys.METRONOME_VOLUME] ?: 0.65f,
            defaultOctave = prefs[Keys.DEFAULT_OCTAVE] ?: 4,
            showKeyLabels = prefs[Keys.SHOW_KEY_LABELS] ?: true,
            pauseAudioInBackground = prefs[Keys.PAUSE_IN_BACKGROUND] ?: false,
            screenModePreset = ScreenModePreset.fromStorageKey(prefs[Keys.SCREEN_MODE_PRESET]),
            uiScalePercent = UiScaleOptions.snapToSupported(
                prefs[Keys.UI_SCALE_PERCENT] ?: UiScaleOptions.DEFAULT_PERCENT
            )
        )
    }

    val recentInstrumentIdsFlow: Flow<List<String>> = context.studioDataStore.data.map { prefs ->
        val raw = prefs[Keys.RECENT_INSTRUMENTS]
        if (raw.isNullOrBlank()) {
            listOf("dxr_grand_ep", "nova_poly_pad", "pulse_pluck", "dxr_wav_sampler")
        } else {
            raw.split(",").filter { it.isNotBlank() }
        }
    }

    val lastOpenedProjectIdFlow: Flow<String?> = context.studioDataStore.data.map { prefs ->
        prefs[Keys.LAST_OPENED_PROJECT_ID]?.takeIf { it.isNotBlank() }
    }

    suspend fun updateMasterVolume(volume: Float) {
        context.studioDataStore.edit { it[Keys.MASTER_VOLUME] = volume.coerceIn(0f, 1f) }
    }

    suspend fun updateSampleRate(rate: Int) {
        context.studioDataStore.edit { it[Keys.SAMPLE_RATE] = rate }
    }

    suspend fun updateBufferFrames(frames: Int) {
        context.studioDataStore.edit { it[Keys.BUFFER_FRAMES] = frames }
    }

    suspend fun updateMetronomeEnabled(enabled: Boolean) {
        context.studioDataStore.edit { it[Keys.METRONOME_ENABLED] = enabled }
    }

    suspend fun updateMetronomeVolume(volume: Float) {
        context.studioDataStore.edit { it[Keys.METRONOME_VOLUME] = volume.coerceIn(0f, 1f) }
    }

    suspend fun updateDefaultOctave(octave: Int) {
        context.studioDataStore.edit { it[Keys.DEFAULT_OCTAVE] = octave.coerceIn(1, 5) }
    }

    suspend fun updateShowKeyLabels(show: Boolean) {
        context.studioDataStore.edit { it[Keys.SHOW_KEY_LABELS] = show }
    }

    suspend fun updatePauseInBackground(pause: Boolean) {
        context.studioDataStore.edit { it[Keys.PAUSE_IN_BACKGROUND] = pause }
    }

    suspend fun recordRecentInstrument(instrumentId: String) {
        context.studioDataStore.edit { prefs ->
            val current = prefs[Keys.RECENT_INSTRUMENTS]?.split(",")?.filter { it.isNotBlank() }
                ?: listOf("dxr_grand_ep", "nova_poly_pad", "pulse_pluck", "dxr_wav_sampler")
            val updated = (listOf(instrumentId) + current.filter { it != instrumentId }).take(5)
            prefs[Keys.RECENT_INSTRUMENTS] = updated.joinToString(",")
        }
    }

    suspend fun updateLastOpenedProjectId(projectId: String?) {
        context.studioDataStore.edit { prefs ->
            if (projectId.isNullOrBlank()) {
                prefs.remove(Keys.LAST_OPENED_PROJECT_ID)
            } else {
                prefs[Keys.LAST_OPENED_PROJECT_ID] = projectId
            }
        }
    }

    suspend fun updateScreenModePreset(preset: ScreenModePreset) {
        context.studioDataStore.edit { prefs ->
            prefs[Keys.SCREEN_MODE_PRESET] = preset.storageKey
        }
    }

    suspend fun updateUiScalePercent(percent: Int) {
        val snapped = UiScaleOptions.snapToSupported(percent)
        context.studioDataStore.edit { prefs ->
            prefs[Keys.UI_SCALE_PERCENT] = snapped
        }
    }
}
