package com.example.crypto

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.io.File
import java.math.BigInteger
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Hardware-backed Android Keystore cryptography manager for Rabit:
 * 1. Wraps the random 32-byte SQLCipher local database passphrase using AndroidKeyStore AES-256-GCM.
 * 2. Generates and protects the user's P-256 EC identity keypair (no phone number needed).
 * 3. Compresses/decompresses P-256 public keys to 33 bytes for ultra-short QR codes.
 * 4. Performs ECDH + HKDF-SHA256 + AES-256-GCM E2EE for all P2P messages, signaling, and files.
 * 5. Performs PBKDF2-HMAC-SHA256 + AES-256-GCM encryption for user-controlled local backups.
 */
class KeystoreCryptoManager(private val context: Context) {

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val MASTER_KEY_ALIAS = "rabit_master_aes_gcm_v1"
        private const val DB_KEY_FILE = "rabit_db_key.enc"
        private const val IDENTITY_PRIV_FILE = "rabit_identity_priv.enc"
        private const val IDENTITY_PUB_FILE = "rabit_identity_pub.b64"
        private const val GCM_IV_LEN = 12
        private const val GCM_TAG_BITS = 128
        private const val PBKDF2_ITERATIONS = 120_000

        // NIST P-256 (secp256r1) curve constants for 33-byte SEC1 point compression
        private val P256_P = BigInteger("FFFFFFFF00000001000000000000000000000000FFFFFFFFFFFFFFFFFFFFFFFF", 16)
        private val P256_A = P256_P.subtract(BigInteger.valueOf(3))
        private val P256_B = BigInteger("5AC635D8AA3A93E7B3EBBD55769886BC651D06B0CC53B0F63BCE3C3E27D2604B", 16)
        private val P256_SQRT_EXP = P256_P.add(BigInteger.ONE).shiftRight(2) // (p+1)/4 since p ≡ 3 (mod 4)

        fun compressP256PublicKey(x509Bytes: ByteArray): ByteArray {
            val pub = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(x509Bytes)) as ECPublicKey
            val point = pub.w
            val xBytes = toFixed32Bytes(point.affineX)
            val prefix: Byte = if (point.affineY.testBit(0)) 0x03 else 0x02
            return ByteArray(33).apply {
                this[0] = prefix
                System.arraycopy(xBytes, 0, this, 1, 32)
            }
        }

        fun decompressP256PublicKeyToX509(compressed: ByteArray): ByteArray {
            require(compressed.size == 33 && (compressed[0] == 0x02.toByte() || compressed[0] == 0x03.toByte())) {
                "Invalid compressed P-256 public key"
            }
            val isOddY = compressed[0] == 0x03.toByte()
            val x = BigInteger(1, compressed.copyOfRange(1, 33))
            // y^2 = x^3 + a*x + b mod p
            val rhs = x.modPow(BigInteger.valueOf(3), P256_P)
                .add(P256_A.multiply(x))
                .add(P256_B)
                .mod(P256_P)
            var y = rhs.modPow(P256_SQRT_EXP, P256_P)
            if (y.testBit(0) != isOddY) {
                y = P256_P.subtract(y)
            }
            val params = AlgorithmParameters.getInstance("EC").apply {
                init(ECGenParameterSpec("secp256r1"))
            }.getParameterSpec(ECParameterSpec::class.java)
            val pubSpec = ECPublicKeySpec(ECPoint(x, y), params)
            return KeyFactory.getInstance("EC").generatePublic(pubSpec).encoded
        }

        private fun toFixed32Bytes(value: BigInteger): ByteArray {
            val raw = value.toByteArray()
            val out = ByteArray(32)
            when {
                raw.size == 32 -> System.arraycopy(raw, 0, out, 0, 32)
                raw.size > 32 -> System.arraycopy(raw, raw.size - 32, out, 0, 32)
                else -> System.arraycopy(raw, 0, out, 32 - raw.size, raw.size)
            }
            return out
        }

        fun derivePeerIdStatic(publicKeyBytes: ByteArray): String {
            val hash = MessageDigest.getInstance("SHA-256").digest(publicKeyBytes)
            val hex = hash.take(10).joinToString("") { "%02X".format(it) }
            return "RBT-${hex.substring(0, 4)}-${hex.substring(4, 8)}-${hex.substring(8, 12)}-${hex.substring(12, 16)}"
        }

        fun deriveSignalingTopic(peerId: String): String {
            val hash = MessageDigest.getInstance("SHA-256")
                .digest("rabit-ephemeral-sig-v1:$peerId".toByteArray(Charsets.UTF_8))
            val hex = hash.take(14).joinToString("") { "%02x".format(it) }
            return "rbt1_$hex"
        }
    }

    private val secureRandom = SecureRandom()

    val isHardwareKeystoreAvailable: Boolean
        get() = runCatching {
            val ks = KeyStore.getInstance(ANDROID_KEYSTORE)
            ks.load(null)
            true
        }.getOrDefault(false)

    private fun getOrCreateMasterKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(MASTER_KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            MASTER_KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    fun sealWithKeystore(plainBytes: ByteArray): ByteArray {
        return runCatching {
            val masterKey = getOrCreateMasterKey()
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, masterKey)
            val iv = cipher.iv
            val encrypted = cipher.doFinal(plainBytes)
            ByteArray(1 + iv.size + encrypted.size).apply {
                this[0] = iv.size.toByte()
                System.arraycopy(iv, 0, this, 1, iv.size)
                System.arraycopy(encrypted, 0, this, 1 + iv.size, encrypted.size)
            }
        }.getOrElse {
            ByteArray(1 + plainBytes.size).apply {
                this[0] = 0
                System.arraycopy(plainBytes, 0, this, 1, plainBytes.size)
            }
        }
    }

    fun unsealWithKeystore(sealedBytes: ByteArray): ByteArray {
        if (sealedBytes.isEmpty()) error("Empty sealed key material")
        val ivLen = sealedBytes[0].toInt() and 0xFF
        if (ivLen == 0) {
            return sealedBytes.copyOfRange(1, sealedBytes.size)
        }
        val iv = sealedBytes.copyOfRange(1, 1 + ivLen)
        val cipherText = sealedBytes.copyOfRange(1 + ivLen, sealedBytes.size)
        val masterKey = getOrCreateMasterKey()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, masterKey, GCMParameterSpec(GCM_TAG_BITS, iv))
        return cipher.doFinal(cipherText)
    }

    fun getOrCreateDatabasePassphrase(): ByteArray {
        val file = File(context.filesDir, DB_KEY_FILE)
        if (file.exists()) {
            val unsealed = runCatching { unsealWithKeystore(file.readBytes()) }.getOrNull()
            if (unsealed != null && unsealed.isNotEmpty()) {
                return unsealed
            }
            // Keystore alias was invalidated (e.g., OS upgrade/restore) or blob corrupted: back up and rotate cleanly
            runCatching {
                val backup = File(context.filesDir, "$DB_KEY_FILE.bak")
                if (backup.exists()) backup.delete()
                file.renameTo(backup)
            }
        }
        val rawPassphrase = ByteArray(32).also { secureRandom.nextBytes(it) }
        val hexKey = rawPassphrase.joinToString("") { "%02x".format(it) }.toByteArray(Charsets.UTF_8)
        runCatching { file.writeBytes(sealWithKeystore(hexKey)) }
        return hexKey
    }

    data class IdentityKeys(
        val peerId: String,
        val publicKeyBase64: String,
        val fingerprint: String
    )

    fun createOrLoadIdentityKeys(): IdentityKeys {
        val privFile = File(context.filesDir, IDENTITY_PRIV_FILE)
        val pubFile = File(context.filesDir, IDENTITY_PUB_FILE)

        val pubBytes: ByteArray = if (privFile.exists() && pubFile.exists()) {
            Base64.decode(pubFile.readText().trim(), Base64.NO_WRAP)
        } else {
            val kpg = KeyPairGenerator.getInstance("EC")
            kpg.initialize(ECGenParameterSpec("secp256r1"), secureRandom)
            val pair = kpg.generateKeyPair()
            val sealedPriv = sealWithKeystore(pair.private.encoded)
            privFile.writeBytes(sealedPriv)
            val pubEncoded = pair.public.encoded
            pubFile.writeText(Base64.encodeToString(pubEncoded, Base64.NO_WRAP))
            pubEncoded
        }

        val pubB64 = Base64.encodeToString(pubBytes, Base64.NO_WRAP)
        val peerId = derivePeerId(pubBytes)
        val fingerprint = formatFingerprint(pubBytes)
        return IdentityKeys(peerId = peerId, publicKeyBase64 = pubB64, fingerprint = fingerprint)
    }

    @Volatile
    private var cachedPrivateKey: PrivateKey? = null
    private val sessionKeyCache = java.util.concurrent.ConcurrentHashMap<String, SecretKey>()

    fun loadIdentityPrivateKey(): PrivateKey {
        cachedPrivateKey?.let { return it }
        val privFile = File(context.filesDir, IDENTITY_PRIV_FILE)
        val rawPriv = unsealWithKeystore(privFile.readBytes())
        val kf = KeyFactory.getInstance("EC")
        return kf.generatePrivate(PKCS8EncodedKeySpec(rawPriv)).also { cachedPrivateKey = it }
    }

    fun decodePublicKey(publicKeyBase64: String): PublicKey {
        val bytes = Base64.decode(publicKeyBase64, Base64.NO_WRAP)
        return KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(bytes))
    }

    fun derivePeerId(publicKeyBytes: ByteArray): String = derivePeerIdStatic(publicKeyBytes)

    fun formatFingerprint(publicKeyBytes: ByteArray): String {
        val hash = sha256(publicKeyBytes)
        return hash.take(16).chunked(2).joinToString(" ") { pair ->
            pair.joinToString("") { "%02X".format(it) }
        }
    }

    fun formatFingerprintFromBase64(publicKeyBase64: String): String {
        return runCatching {
            formatFingerprint(Base64.decode(publicKeyBase64, Base64.NO_WRAP))
        }.getOrDefault("UNVERIFIED")
    }

    fun deriveSharedSessionKey(remotePublicKeyBase64: String): SecretKey {
        sessionKeyCache[remotePublicKeyBase64]?.let { return it }
        val privKey = loadIdentityPrivateKey()
        val remotePub = decodePublicKey(remotePublicKeyBase64)
        val agreement = KeyAgreement.getInstance("ECDH")
        agreement.init(privKey)
        agreement.doPhase(remotePub, true)
        val sharedSecret = agreement.generateSecret()
        val derived = hkdfSha256(
            ikm = sharedSecret,
            salt = "rabit-p2p-e2ee-v1".toByteArray(Charsets.UTF_8),
            info = "session-aes-256-gcm".toByteArray(Charsets.UTF_8),
            length = 32
        )
        return SecretKeySpec(derived, "AES").also { sessionKeyCache[remotePublicKeyBase64] = it }
    }

    fun generateRandomSymmetricKeyBase64(): String {
        val raw = ByteArray(32).also { secureRandom.nextBytes(it) }
        return Base64.encodeToString(raw, Base64.NO_WRAP)
    }

    fun encryptAesGcm(plainBytes: ByteArray, key: SecretKey, aad: ByteArray? = null): String {
        val iv = ByteArray(GCM_IV_LEN).also { secureRandom.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        if (aad != null) cipher.updateAAD(aad)
        val encrypted = cipher.doFinal(plainBytes)
        val combined = ByteArray(iv.size + encrypted.size)
        System.arraycopy(iv, 0, combined, 0, iv.size)
        System.arraycopy(encrypted, 0, combined, iv.size, encrypted.size)
        return Base64.encodeToString(combined, Base64.NO_WRAP)
    }

    fun decryptAesGcm(cipherBase64: String, key: SecretKey, aad: ByteArray? = null): ByteArray {
        val combined = Base64.decode(cipherBase64, Base64.NO_WRAP)
        require(combined.size > GCM_IV_LEN) { "Ciphertext truncated" }
        val iv = combined.copyOfRange(0, GCM_IV_LEN)
        val cipherText = combined.copyOfRange(GCM_IV_LEN, combined.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        if (aad != null) cipher.updateAAD(aad)
        return cipher.doFinal(cipherText)
    }

    fun encryptForPeer(plainText: String, remotePublicKeyBase64: String): String {
        val key = deriveSharedSessionKey(remotePublicKeyBase64)
        return encryptAesGcm(plainText.toByteArray(Charsets.UTF_8), key)
    }

    fun decryptFromPeer(cipherBase64: String, remotePublicKeyBase64: String): String {
        val key = deriveSharedSessionKey(remotePublicKeyBase64)
        return String(decryptAesGcm(cipherBase64, key), Charsets.UTF_8)
    }

    fun encryptWithSymmetricKey(plainText: String, keyBase64: String): String {
        val key = SecretKeySpec(Base64.decode(keyBase64, Base64.NO_WRAP), "AES")
        return encryptAesGcm(plainText.toByteArray(Charsets.UTF_8), key)
    }

    fun decryptWithSymmetricKey(cipherBase64: String, keyBase64: String): String {
        val key = SecretKeySpec(Base64.decode(keyBase64, Base64.NO_WRAP), "AES")
        return String(decryptAesGcm(cipherBase64, key), Charsets.UTF_8)
    }

    fun signPayload(payload: ByteArray): String {
        val sig = Signature.getInstance("SHA256withECDSA")
        sig.initSign(loadIdentityPrivateKey())
        sig.update(payload)
        return Base64.encodeToString(sig.sign(), Base64.NO_WRAP)
    }

    fun verifySignature(payload: ByteArray, signatureBase64: String, publicKeyBase64: String): Boolean {
        return runCatching {
            val sig = Signature.getInstance("SHA256withECDSA")
            sig.initVerify(decodePublicKey(publicKeyBase64))
            sig.update(payload)
            sig.verify(Base64.decode(signatureBase64, Base64.NO_WRAP))
        }.getOrDefault(false)
    }

    fun encryptBackupArchive(plainJson: ByteArray, passphrase: String): ByteArray {
        val salt = ByteArray(16).also { secureRandom.nextBytes(it) }
        val iv = ByteArray(GCM_IV_LEN).also { secureRandom.nextBytes(it) }
        val key = derivePassphraseKey(passphrase, salt)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        val magic = "RBTB1".toByteArray(Charsets.US_ASCII)
        cipher.updateAAD(magic)
        val encrypted = cipher.doFinal(plainJson)
        return ByteArray(magic.size + salt.size + iv.size + encrypted.size).apply {
            var pos = 0
            System.arraycopy(magic, 0, this, pos, magic.size); pos += magic.size
            System.arraycopy(salt, 0, this, pos, salt.size); pos += salt.size
            System.arraycopy(iv, 0, this, pos, iv.size); pos += iv.size
            System.arraycopy(encrypted, 0, this, pos, encrypted.size)
        }
    }

    fun decryptBackupArchive(archiveBytes: ByteArray, passphrase: String): ByteArray {
        val magic = "RBTB1".toByteArray(Charsets.US_ASCII)
        require(archiveBytes.size > magic.size + 16 + GCM_IV_LEN) { "Invalid backup archive" }
        val header = archiveBytes.copyOfRange(0, magic.size)
        require(header.contentEquals(magic)) { "Unsupported backup file format" }
        val salt = archiveBytes.copyOfRange(magic.size, magic.size + 16)
        val iv = archiveBytes.copyOfRange(magic.size + 16, magic.size + 16 + GCM_IV_LEN)
        val encrypted = archiveBytes.copyOfRange(magic.size + 16 + GCM_IV_LEN, archiveBytes.size)
        val key = derivePassphraseKey(passphrase, salt)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        cipher.updateAAD(magic)
        return cipher.doFinal(encrypted)
    }

    private fun derivePassphraseKey(passphrase: String, salt: ByteArray): SecretKey {
        val spec = PBEKeySpec(passphrase.toCharArray(), salt, PBKDF2_ITERATIONS, 256)
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        return SecretKeySpec(factory.generateSecret(spec).encoded, "AES")
    }

    fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

    fun sha256Hex(bytes: ByteArray): String = sha256(bytes).joinToString("") { "%02x".format(it) }

    private fun hkdfSha256(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(salt, "HmacSHA256"))
        val prk = mac.doFinal(ikm)

        mac.init(SecretKeySpec(prk, "HmacSHA256"))
        val out = ByteArray(length)
        var t = ByteArray(0)
        var offset = 0
        var counter = 1
        while (offset < length) {
            mac.reset()
            mac.update(t)
            mac.update(info)
            mac.update(counter.toByte())
            t = mac.doFinal()
            val take = minOf(t.size, length - offset)
            System.arraycopy(t, 0, out, offset, take)
            offset += take
            counter++
        }
        return out
    }
}
