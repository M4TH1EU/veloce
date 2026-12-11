package ch.broillet.veloce.connection

import android.content.Context
import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import androidx.core.content.edit
import ch.broillet.veloce.protocol.PemIdentity
import ch.broillet.veloce.protocol.TlsEngine
import ch.broillet.veloce.io.readAtMost
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.ByteArrayOutputStream
import java.net.URL
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.cert.X509Certificate
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.net.ssl.HttpsURLConnection

class IdentityStore(private val context: Context) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "projection.p12"))
    private val preferences = context.getSharedPreferences("projection_identity", Context.MODE_PRIVATE)
    private val header = "VELOCE-P12-1".toByteArray()
    val exists: Boolean get() = file.baseFile.exists()
    val httpsSource: String? get() = preferences.getString("https_source", null)

    @Synchronized fun tls(): TlsEngine = TlsEngine(read(), charArrayOf())

    @Synchronized fun certificate(): X509Certificate? {
        if (!exists) return null
        val store = read()
        return store.aliases().toList().firstNotNullOfOrNull { alias ->
            (store.getCertificate(alias) as? X509Certificate)?.takeIf { store.isKeyEntry(alias) }
        }
    }

    @Synchronized fun remove() {
        file.delete()
        check(!exists) { "Could not remove the projection identity" }
        saveSource(null)
    }

    @Synchronized fun installDefault() {
        val base = "https://raw.githubusercontent.com/opencardev/aasdk/9bf6adf933665dee26532201719fac14a047ccf1/cert/"
        val certificate = verifiedDownload(base + "headunit.crt", "85b5043a09b1ba9464f745e6917bdbaa2bc582fe48cb727a7787c1a832a773e4")
        val key = verifiedDownload(base + "headunit.key", "9e837a172a1eef5b05cda9df9d086753639648a17f76c2c939bcbd094aa972f2")
        write(PemIdentity.read(certificate, key), personal = false)
        saveSource(null)
    }

    @Synchronized fun importPkcs12(document: Uri, password: CharArray) {
        installPkcs12(readDocument(document), password)
        saveSource(null)
    }

    @Synchronized fun importHttps(url: String, password: CharArray) {
        installPkcs12(download(url, MAX_IMPORT_BYTES), password)
        val address = URL(url)
        saveSource(url.takeIf { address.query == null && address.ref == null })
    }

    @Synchronized fun importCertificate(certificate: Uri, key: Uri) {
        write(PemIdentity.read(readDocument(certificate), readDocument(key)), personal = true)
        saveSource(null)
    }

    private fun saveSource(url: String?) { preferences.edit { putString("https_source", url) } }

    private fun installPkcs12(data: ByteArray, password: CharArray) {
        val input = KeyStore.getInstance("PKCS12").apply { load(data.inputStream(), password) }
        val keys = input.aliases().toList().filter { input.entryInstanceOf(it, KeyStore.PrivateKeyEntry::class.java) }
        require(keys.size == 1) { "The file must contain one certificate and its private key" }
        val alias = keys.single()
        write(PemIdentity.verified(input.getKey(alias, password) as PrivateKey, input.getCertificateChain(alias)), personal = true)
    }

    private fun read(): KeyStore {
        val stored = file.openRead().use { it.readBounded(MAX_IMPORT_BYTES * 2) }
        val data = if (stored.size > header.size + 12 + 16 && stored.copyOfRange(0, header.size).contentEquals(header)) {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, encryptionKey(create = false), GCMParameterSpec(128, stored, header.size, 12))
            cipher.doFinal(stored, header.size + 12, stored.size - header.size - 12)
        } else stored
        return try { KeyStore.getInstance("PKCS12").apply { load(data.inputStream(), charArrayOf()) } }
        finally { data.fill(0) }
    }

    private fun write(store: KeyStore, personal: Boolean) {
        val serialized = ByteArrayOutputStream().also { store.store(it, charArrayOf()) }.toByteArray()
        val contents = if (personal) try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, encryptionKey(create = true))
            header + cipher.iv + cipher.doFinal(serialized)
        } finally { serialized.fill(0) } else serialized
        val output = file.startWrite()
        try {
            output.write(contents)
            file.finishWrite(output)
        } catch (error: Exception) {
            file.failWrite(output)
            throw error
        }
    }

    private fun encryptionKey(create: Boolean): SecretKey {
        val alias = "veloce_projection_identity"
        val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keys.getKey(alias, null) as? SecretKey)?.let { return it }
        check(create) { "The device key for this projection identity is missing" }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }

    private fun readDocument(uri: Uri): ByteArray = checkNotNull(context.contentResolver.openInputStream(uri)) {
        "Could not open the selected document"
    }.use { it.readBounded(MAX_IMPORT_BYTES) }

    private fun InputStream.readBounded(limit: Int): ByteArray = readAtMost(limit + 1).also {
        if (it.size > limit) throw IOException("Projection identity file is too large")
    }

    private fun verifiedDownload(url: String, digest: String): ByteArray {
        val bytes = download(url, 16_384)
        val actual = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        if (actual != digest) throw IOException("Certificate download checksum mismatch")
        return bytes
    }

    private fun download(url: String, limit: Int): ByteArray {
        val source = URL(url)
        require(source.protocol == "https" && source.host.isNotBlank() && source.userInfo == null) { "Enter a valid HTTPS address" }
        val connection = (source.openConnection() as HttpsURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 15_000
            instanceFollowRedirects = false
        }
        try {
            if (connection.responseCode != 200) throw IOException("Certificate download failed (HTTP ${connection.responseCode})")
            return connection.inputStream.use { it.readBounded(limit) }
        } finally {
            connection.disconnect()
        }
    }

    private companion object { const val MAX_IMPORT_BYTES = 1024 * 1024 }
}
