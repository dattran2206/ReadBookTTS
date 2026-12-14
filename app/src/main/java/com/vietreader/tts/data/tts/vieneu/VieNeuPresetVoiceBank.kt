package com.vietreader.tts.data.tts.vieneu

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.io.InputStream
import java.util.zip.GZIPInputStream

/**
 * Loads precomputed `speaker_emb` (192-d) and codec `codes` (`T x 16`) for VieNeu-TTS v3 Turbo
 * preset voices from `assets/vieneu_voices_v3.gzbin`.
 */
class VieNeuPresetVoiceBank(private val context: Context) {

    companion object {
        private const val TAG = "VieNeuPresetVoiceBank"
        private const val ASSET_NAME = "vieneu_voices_v3.gzbin"
    }

    data class PresetVoiceData(
        val key: String,
        val speakerEmb: FloatArray,
        val refCodes: Array<IntArray>
    )

    @Volatile
    private var defaultKey: String? = null

    @Volatile
    private var cachedVoice: PresetVoiceData? = null

    @Volatile
    private var cachedRequestedKey: String? = null

    fun loadPreset(key: String): PresetVoiceData {
        val current = cachedVoice
        if (current != null && (current.key == key || cachedRequestedKey == key)) {
            return current
        }

        val resolved = context.assets.open(ASSET_NAME).use { raw ->
            parsePresetFromStream(raw, key)
        }
        cachedVoice = resolved
        cachedRequestedKey = key
        return resolved
    }

    internal fun parsePresetFromStream(raw: InputStream, requestedKey: String): PresetVoiceData {
        val jsonText = GZIPInputStream(raw).bufferedReader(Charsets.UTF_8).use { it.readText() }
        val root = JSONObject(jsonText)
        val fallbackKey = root.optString("default_voice", "Hải Đăng")
        defaultKey = fallbackKey
        val presets = root.getJSONObject("presets")

        val actualKey = if (presets.has(requestedKey)) requestedKey else fallbackKey
        if (actualKey != requestedKey) {
            Log.w(TAG, "Preset '$requestedKey' not found; falling back to '$actualKey'")
        }
        val entry = presets.getJSONObject(actualKey)

        val embArr = entry.getJSONArray("speaker_emb")
        val speakerEmb = FloatArray(embArr.length()) { i -> embArr.getDouble(i).toFloat() }

        val codesArr = entry.optJSONArray("codes") ?: entry.optJSONArray("ref_codes")
        val refCodes = if (codesArr != null) {
            Array(codesArr.length()) { row ->
                val inner = codesArr.getJSONArray(row)
                IntArray(inner.length()) { col -> inner.getInt(col) }
            }
        } else {
            emptyArray()
        }

        return PresetVoiceData(
            key = actualKey,
            speakerEmb = speakerEmb,
            refCodes = refCodes
        )
    }
}
