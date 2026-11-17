package org.kundakarlab.nimsfastsummarymobile

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class SecureSettings @JvmOverloads constructor(
    context: Context,
    private val crypto: SettingsCrypto = AndroidKeyStoreSettingsCrypto,
    preferencesName: String = "nims_mobile_settings"
) {
    private val prefs = context.getSharedPreferences(preferencesName, Context.MODE_PRIVATE)
    private val clinical = EncryptedClinicalPreferences(
        get = { key -> prefs.getString(key, null) },
        put = { key, value -> prefs.edit().putString(key, value).apply() },
        remove = { key -> prefs.edit().remove(key).apply() },
        crypto = crypto,
        alias = CLINICAL_KEY_ALIAS
    )

    init { migrateClinicalData() }

    fun helperUrl(): String = prefs.getString("helper_url", "") ?: ""
    fun hospitalCode(): String = prefs.getString("hospital_code", "33101")?.takeIf { it.isNotBlank() } ?: "33101"
    fun lastCrNo(): String = clinical.read(KEY_LAST_CR_ENC)
    fun recentCrs(): List<String> = clinical.read(KEY_RECENT_CRS_ENC).split(",").map { it.trim() }.filter { Regex("""\d{15}""").matches(it) }
    fun lastSummaryJson(): String = clinical.read(KEY_LAST_SUMMARY_ENC)
    fun physicianNote(): String = clinical.read(KEY_NOTE_ENC)
    fun processingMode(): org.kundakarlab.nimsfastsummarymobile.domain.model.ProcessingMode = runCatching { org.kundakarlab.nimsfastsummarymobile.domain.model.ProcessingMode.valueOf(prefs.getString("processing_mode", "LOCAL_ONLY") ?: "LOCAL_ONLY") }.getOrDefault(org.kundakarlab.nimsfastsummarymobile.domain.model.ProcessingMode.LOCAL_ONLY)

    fun saveHospitalCode(value: String) {
        val clean = value.filter(Char::isDigit).ifBlank { "33101" }
        prefs.edit().putString("hospital_code", clean).apply()
    }
    fun saveCrLookup(crNo: String) {
        val clean = crNo.filter(Char::isDigit)
        if (!Regex("""\d{15}""").matches(clean)) return
        clinical.write(KEY_LAST_CR_ENC, clean, "last_cr_no")
        val updated = (listOf(clean) + recentCrs()).distinct().take(5)
        clinical.write(KEY_RECENT_CRS_ENC, updated.joinToString(","), "recent_crs")
    }
    fun saveHelperUrl(value: String) { prefs.edit().putString("helper_url", HelperSettingsValidator.normalizeUrl(value)).apply() }
    fun apiKey(): String = decryptPref("helper_key", HELPER_KEY_ALIAS, clearOnFailure = { clearApiKey() })
    fun hasApiKey(): Boolean = prefs.getString("helper_key", "").orEmpty().isNotBlank() && apiKey().isNotBlank()
    fun saveApiKey(value: String) { if (value.isNotBlank()) prefs.edit().putString("helper_key", encodeEncrypted(crypto.encrypt(value, HELPER_KEY_ALIAS))).apply() }
    fun saveLastSummaryJson(value: String) { clinical.write(KEY_LAST_SUMMARY_ENC, value, "last_summary_json") }
    fun savePhysicianNote(value: String) { clinical.write(KEY_NOTE_ENC, value, "physician_note") }
    fun saveProcessingMode(value: org.kundakarlab.nimsfastsummarymobile.domain.model.ProcessingMode) { prefs.edit().putString("processing_mode", value.name).apply() }
    fun clearResults() { prefs.edit().remove(KEY_LAST_SUMMARY_ENC).remove("last_summary_json").apply() }
    fun clearPhysicianNote() { prefs.edit().remove(KEY_NOTE_ENC).remove("physician_note").apply() }
    fun clearHelperSettings() { prefs.edit().remove("helper_url").remove("helper_key").apply() }
    fun clearAllLocalData() { prefs.edit().remove(KEY_LAST_SUMMARY_ENC).remove(KEY_NOTE_ENC).remove(KEY_LAST_CR_ENC).remove(KEY_RECENT_CRS_ENC).remove("last_summary_json").remove("physician_note").apply() }
    fun clearApiKey() { prefs.edit().remove("helper_key").apply() }

    private fun migrateClinicalData() {
        clinical.migrate(KEY_LAST_SUMMARY_ENC, "last_summary_json")
        clinical.migrate(KEY_NOTE_ENC, "physician_note")
    }

    private fun decryptPref(key: String, alias: String, clearOnFailure: () -> Unit): String {
        val value = prefs.getString(key, "") ?: ""
        if (value.isBlank()) return ""
        return try {
            crypto.decrypt(decodeEncrypted(value), alias)
        } catch (_: Exception) {
            clearOnFailure(); ""
        }
    }

    private fun encodeEncrypted(value: String): String = "enc:v1:$value"
    private fun decodeEncrypted(value: String): String = if (value.startsWith("enc:v1:")) value.removePrefix("enc:v1:") else value

    companion object {
        private const val HELPER_KEY_ALIAS = "nims_fast_summary_helper_key"
        private const val CLINICAL_KEY_ALIAS = "nims_fast_summary_local_data_key"
        const val KEY_LAST_SUMMARY_ENC = "last_summary_json_encrypted"
        const val KEY_NOTE_ENC = "physician_note_encrypted"
        const val KEY_LAST_CR_ENC = "last_cr_no_encrypted"
        const val KEY_RECENT_CRS_ENC = "recent_crs_encrypted"
    }
}

interface SettingsCrypto {
    fun encrypt(value: String, alias: String): String
    fun decrypt(value: String, alias: String): String
}

object AndroidKeyStoreSettingsCrypto : SettingsCrypto {
    override fun encrypt(value: String, alias: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey(alias))
        val ciphertext = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(cipher.iv + ciphertext, Base64.NO_WRAP)
    }

    override fun decrypt(value: String, alias: String): String {
        val bytes = Base64.decode(value, Base64.NO_WRAP)
        val iv = bytes.copyOfRange(0, 12)
        val ciphertext = bytes.copyOfRange(12, bytes.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, secretKey(alias), GCMParameterSpec(128, iv))
        return String(cipher.doFinal(ciphertext), Charsets.UTF_8)
    }

    private fun secretKey(alias: String): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keyStore.getKey(alias, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }
}
