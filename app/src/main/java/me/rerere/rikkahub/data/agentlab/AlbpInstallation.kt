package me.rerere.rikkahub.data.agentlab

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.io.RandomAccessFile
import java.security.*
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.UUID

internal object AlbpInstallation {
    private const val STORE = "AndroidKeyStore"
    private const val ALIAS = "albp.studio.p256.v1"
    fun instance(context: Context) = load(context.noBackupFilesDir, ALIAS)

    fun existing(context: Context): Pair<String, String> {
        val id = load(context.noBackupFilesDir, ALIAS, create = false)
        val bytes = KeyStore.getInstance(STORE).apply { load(null) }.getCertificate(ALIAS).publicKey.encoded
        valid(load(context.noBackupFilesDir, ALIAS, create = false) == id, "INSTANCE_CHANGED")
        return id to Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    fun pairingKey(context: Context, expected: String): String {
        check(instance(context) == expected)
        val store = KeyStore.getInstance(STORE).apply { load(null) }
        val bytes = store.getCertificate(ALIAS).publicKey.encoded
        check(instance(context) == expected)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    fun confirm(context: Context, transcript: String) = sign(context, transcript, null)

    fun hello(context: Context, transcript: String, challenge: String): String {
        require(challenge.length == 43 && Base64.getUrlEncoder().withoutPadding()
            .encodeToString(Base64.getUrlDecoder().decode(challenge)) == challenge)
        return sign(context, transcript, challenge)
    }

    fun signE2(context: Context, transcript: String, input: String): String {
        val parts = transcript.lines()
        require(input.substringBefore('\n') in setOf("STUDIO-REVERSE", "STUDIO-ACCEPT"))
        require(input.lines().drop(1).take(4) == listOf("ALBP/1", AlbpSchema.PROFILE, "E2.1", PairProof.digest(transcript)))
        val identity = parts[3] to parts[5]
        check(existing(context) == identity)
        val store = KeyStore.getInstance(STORE).apply { load(null) }
        val bytes = Signature.getInstance("SHA256withECDSA").run {
            initSign(store.getKey(ALIAS, null) as PrivateKey)
            update(input.toByteArray())
            sign()
        }
        check(existing(context) == identity)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    private fun sign(context: Context, transcript: String, challenge: String?): String {
        val fields = transcript.split('\n')
        require(fields.size == 9 && fields[0] == "ALBP/1" && fields[2] == "1")
        check(pairingKey(context, fields[3]) == fields[5])
        val store = KeyStore.getInstance(STORE).apply { load(null) }
        val proof = Signature.getInstance("SHA256withECDSA").run {
            initSign(store.getKey(ALIAS, null) as PrivateKey)
            update("S\n$transcript".toByteArray())
            if (challenge != null) update("\n$challenge".toByteArray())
            sign()
        }
        check(pairingKey(context, fields[3]) == fields[5])
        return Base64.getUrlEncoder().withoutPadding().encodeToString(proof)
    }

    // One writer across both threads and processes. Never adopt 429's unsigned ID.
    @Synchronized
    internal fun load(dir: File, alias: String, create: Boolean = true): String =
        RandomAccessFile(File(dir, "$alias.lock"), "rw").use { file ->
            file.channel.lock().use { resolve(AtomicFile(File(dir, alias)), alias, create) }
        }

    private fun resolve(record: AtomicFile, alias: String, create: Boolean): String {
        val store = KeyStore.getInstance(STORE).apply { load(null) }
        val data = try {
            record.openRead().use { input ->
                if (input.available() in 1..512) input.readBytes().toString(Charsets.US_ASCII) else null
            }
        } catch (e: java.io.FileNotFoundException) {
            if (record.baseFile.exists()) throw e
            null
        }
        val id = data?.substringBefore(':')
        val key = store.getKey(alias, null) as? PrivateKey
        val pub = store.getCertificate(alias)?.publicKey
        if (id != null && key != null && pub != null &&
            runCatching { UUID.fromString(id).let { it.version() == 4 && it.variant() == 2 && it.toString() == id } }.getOrDefault(false) &&
            validRecord(requireNotNull(data), id, pub)
        ) {
            // Check possession locally; no caller-controlled signing oracle.
            val nonce = ByteArray(32).also { SecureRandom().nextBytes(it) }
            val proof = Signature.getInstance("SHA256withECDSA").run {
                initSign(key); update(nonce); sign()
            }
            check(Signature.getInstance("SHA256withECDSA").run {
                initVerify(pub); update(nonce); verify(proof)
            })
            return id
        }
        valid(create, "INSTANCE_CHANGED")
        // Replace both halves together. Provider errors abort instead of falling back.
        val pair = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, STORE).run {
            initialize(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_SHA256).build())
            generateKeyPair()
        }
        val fresh = UUID.randomUUID().toString()
        val body = body(fresh, pair.public)
        val signature = Signature.getInstance("SHA256withECDSA").run {
            initSign(pair.private); update(body); sign()
        }
        val bytes = body + byteArrayOf(58) + Base64.getEncoder().encode(signature)
        check(validRecord(bytes.toString(Charsets.US_ASCII), fresh, pair.public))
        val output = record.startWrite()
        try {
            output.write(bytes)
            record.finishWrite(output)
        } catch (e: Exception) {
            record.failWrite(output)
            throw e
        }
        check(record.readFully().contentEquals(bytes))
        return fresh
    }

    private fun body(id: String, key: PublicKey) =
        "$id:${Base64.getEncoder().encodeToString(key.encoded)}".toByteArray(Charsets.US_ASCII)

    private fun validRecord(data: String, id: String, key: PublicKey): Boolean {
        val body = body(id, key)
        if (data.substringBeforeLast(':') != body.toString(Charsets.US_ASCII)) return false
        val encoded = data.substringAfterLast(':')
        val signature = try { Base64.getDecoder().decode(encoded) } catch (_: IllegalArgumentException) { return false }
        if (Base64.getEncoder().encodeToString(signature) != encoded) return false
        return Signature.getInstance("SHA256withECDSA").run {
            initVerify(key); update(body)
            try { verify(signature) } catch (_: SignatureException) { false }
        }
    }
}
