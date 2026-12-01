package me.ash.reader.infrastructure.chatgpt

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
internal data class ChatGptCredentials(
    val hostId: String = "urn:uuid:${UUID.randomUUID()}",
    val clientId: String? = null,
    val subject: String? = null,
    val email: String? = null,
    val idToken: String? = null,
    val accessToken: String? = null,
    val refreshToken: String? = null,
    val expiresAt: Long = 0,
    val scopes: Set<String> = emptySet(),
    val planWelcomeSeen: Boolean = false,
) {
    val accountId: String?
        get() = if (clientId != null && subject != null) {
            sha256Base64Url("$clientId\n$subject")
        } else null

    fun withoutSession() = copy(
        idToken = null,
        accessToken = null,
        refreshToken = null,
        expiresAt = 0,
        scopes = emptySet(),
    )
}

internal class ChatGptCredentialStore @Inject constructor(@ApplicationContext context: Context) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "chatgpt-session"))

    fun load(): ChatGptCredentials {
        val bytes = try {
            file.readFully()
        } catch (_: java.io.FileNotFoundException) {
            return ChatGptCredentials()
        }
        require(bytes.size > IV_BYTES && bytes.size <= 64 * 1024)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(
            Cipher.DECRYPT_MODE,
            secretKey(generate = false),
            GCMParameterSpec(128, bytes, 0, IV_BYTES),
        )
        return Json.decodeFromString(
            cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES).decodeToString()
        )
    }

    fun save(credentials: ChatGptCredentials) {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey(generate = true))
        require(cipher.iv.size == IV_BYTES)
        val bytes = cipher.iv + cipher.doFinal(Json.encodeToString(credentials).encodeToByteArray())
        val stream = file.startWrite()
        try {
            stream.write(bytes)
            file.finishWrite(stream)
        } catch (error: Exception) {
            file.failWrite(stream)
            throw error
        }
    }

    fun delete() = file.delete()

    private fun secretKey(generate: Boolean): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        check(generate)
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(
                    KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build()
            )
            generateKey()
        }
    }

    private companion object {
        const val KEY_ALIAS = "readyou.chatgpt.session.v1"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
    }
}
