package com.ytalarm.pair

import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * One side's EC key pair (P-256) for pairing. Made when "Send my alarm" or "Get an alarm" is pressed and kept while
 * that screen is up, so a tap retried after a lost link derives the same pair key as the first try. Thrown away once
 * paired: only the derived key is kept.
 */
class PairingKeys private constructor(internal val keyPair: KeyPair) {
    /** The public key, X.509-encoded (91 bytes): what the other phone receives. */
    internal val public: ByteArray get() = keyPair.public.encoded

    companion object {
        fun generate(): PairingKeys = PairingKeys(
            KeyPairGenerator.getInstance("EC").run {
                initialize(ECGenParameterSpec("secp256r1"), PairCrypto.random)
                generateKeyPair()
            },
        )
    }
}

/**
 * The proofs and keys behind a tap. ECDH on P-256 and HMAC-SHA256, both in every Android version the app supports
 * and in the JVM the tests run on.
 */
internal object PairCrypto {
    const val KEY = 32
    const val NONCE = 16
    const val PROOF = 16
    const val PAIR_ID = 8

    val random = SecureRandom()

    fun nonce() = ByteArray(NONCE).also(random::nextBytes)

    /** The secret [own] shares with the phone whose public key is [theirs]; null when that isn't a P-256 key. */
    fun sharedSecret(own: PairingKeys, theirs: ByteArray): ByteArray? = runCatching {
        val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(theirs)) as ECPublicKey
        val ours = (own.keyPair.public as ECPublicKey).params
        if (key.params.curve != ours.curve || key.params.order != ours.order) return null
        KeyAgreement.getInstance("ECDH").run {
            init(own.keyPair.private)
            doPhase(key, true)
            generateSecret()
        }
    }.getOrNull()

    /**
     * The pair's key, from the ECDH [secret] and the [transcript] of the pairing hello (both public keys and names), so
     * the key is tied to those exact messages. HKDF-SHA256 with one block of output.
     */
    fun pairKey(secret: ByteArray, transcript: ByteArray): ByteArray {
        val prk = hmac("yt-alarm pair v1".encodeToByteArray()).doFinal(secret)
        return hmac(prk).run {
            update(transcript)
            update(1.toByte())
            doFinal()
        }
    }

    /** A short public name for the pair, from its key: lets a card say "not paired with this phone". */
    fun pairId(key: ByteArray): ByteArray = proof(key, "pair id").copyOf(PAIR_ID)

    /**
     * A proof that the sender holds [key]: an HMAC over [label] and [parts], cut to [PROOF] bytes. Each part goes in
     * after its length, so no two lists of parts give the same input.
     */
    fun proof(key: ByteArray, label: String, vararg parts: ByteArray): ByteArray = hmac(key).run {
        update(lengthPrefixed(label.encodeToByteArray()))
        parts.forEach { update(lengthPrefixed(it)) }
        doFinal().copyOf(PROOF)
    }

    fun hash(vararg parts: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").run {
        parts.forEach { update(lengthPrefixed(it)) }
        digest()
    }

    /** Compares in constant time, as proofs should be. */
    fun same(a: ByteArray, b: ByteArray) = MessageDigest.isEqual(a, b)

    private fun hmac(key: ByteArray): Mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }

    private fun lengthPrefixed(b: ByteArray) =
        byteArrayOf((b.size shr 24).toByte(), (b.size shr 16).toByte(), (b.size shr 8).toByte(), b.size.toByte()) + b
}
