package com.liquidtv.launcher.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Locks a small secret (the Gemini API key) with a key that lives in the TV's own keystore and
 * cannot be read out of it, so a copy of the app's files is no use without this TV.
 */
object SecretBox {
    private const val TAG = "LiquidTV_Secret"
    private const val ALIAS = "liquidtv_secrets"
    private const val STORE = "AndroidKeyStore"
    private const val CIPHER = "AES/GCM/NoPadding"

    /** [text] locked, or null when this TV's keystore does not work. */
    fun lock(text: String): String? = try {
        val c = Cipher.getInstance(CIPHER).apply { init(Cipher.ENCRYPT_MODE, key()) }
        join(c.iv, c.doFinal(text.toByteArray(Charsets.UTF_8)))
    } catch (e: Exception) {
        Log.w(TAG, "Could not lock: ${e.javaClass.simpleName}")
        null
    }

    /** What [lock] was given, or null when it cannot be opened (right now). */
    fun open(locked: String): String? = try {
        split(locked)?.let { (iv, data) ->
            val c = Cipher.getInstance(CIPHER).apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv)) }
            String(c.doFinal(data), Charsets.UTF_8)
        }
    } catch (e: Exception) {
        Log.w(TAG, "Could not open: ${e.javaClass.simpleName}")
        null
    }

    private fun join(iv: ByteArray, data: ByteArray) =
        Base64.encodeToString(iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(data, Base64.NO_WRAP)

    private fun split(s: String): Pair<ByteArray, ByteArray>? {
        val at = s.indexOf(':')
        if (at <= 0) return null
        return Base64.decode(s.substring(0, at), Base64.NO_WRAP) to Base64.decode(s.substring(at + 1), Base64.NO_WRAP)
    }

    @Synchronized
    private fun key(): SecretKey {
        val store = KeyStore.getInstance(STORE).apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, STORE).apply {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build()
            )
        }.generateKey()
    }

    /** Google turned [key] down lately, so a question went without Gemini. Cleared by its next answer. */
    fun refused(key: String): Boolean = refusedKey != null && refusedKey == key

    fun noteAnswer(key: String, refused: Boolean) {
        if (refused) refusedKey = key else if (refusedKey == key) refusedKey = null
    }

    @Volatile private var refusedKey: String? = null

    /** Does this reply from Google say that the key itself is no good (and not that a quota ran out)? */
    fun saysKeyIsBad(code: Int, body: String?): Boolean =
        code == 401 || ((code == 400 || code == 403) && body.orEmpty().let { "API_KEY_INVALID" in it || "API key not valid" in it || "API key expired" in it || "reported as leaked" in it })

    /** True for text that is a Google API key: it must never be asked, searched for or kept as a question. */
    fun looksLikeApiKey(text: String): Boolean = API_KEY.matches(text.trim())

    private val API_KEY = Regex("""AIza[0-9A-Za-z_\-]{30,}|AQ\.[0-9A-Za-z_\-.]{20,}""")
}
