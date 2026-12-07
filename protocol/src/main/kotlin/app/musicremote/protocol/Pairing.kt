package app.musicremote.protocol

import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Remote pairing. The phone advertises `_touch-remote._tcp` with a public `Pair` value and shows a
 * 4-digit code. Music calls `/pair?pairingcode=<hash>&servicename=<library id>`, where the hash is
 * MD5(Pair + each digit followed by NUL) in uppercase hex. The reply carries the GUID that Music will
 * accept at `/login` from then on.
 *
 * Unlike older clients, the GUID here is a separate secret, not the public `Pair` value, so a device
 * that only saw the Bonjour advert cannot log in.
 */
object Pairing {
    private val rng = SecureRandom()

    fun hash(pair: String, code: String): String {
        require(pair.length == 16) { "Pair must be 16 hex chars" }
        require(code.length == 4 && code.all { it in '0'..'9' }) { "code must be 4 digits" }
        val md = MessageDigest.getInstance("MD5")
        md.update(pair.toByteArray(Charsets.US_ASCII))
        for (d in code) {
            md.update(d.code.toByte())
            md.update(0)
        }
        return md.digest().toHex()
    }

    /** True if [pairingCode] from Music matches. Constant-time compare. */
    fun verify(pair: String, code: String, pairingCode: String): Boolean =
        MessageDigest.isEqual(hash(pair, code).toByteArray(), pairingCode.uppercase().toByteArray())

    fun response(guid: ByteArray, deviceName: String, deviceType: String = "iPod"): ByteArray {
        require(guid.size == 8)
        return Dmap.write {
            container("cmpa") {
                bytes("cmpg", guid)
                string("cmnm", deviceName)
                string("cmty", deviceType)
            }
        }
    }

    fun newPairId(): String = randomBytes(8).toHex()
    fun newGuid(): ByteArray = randomBytes(8)
    fun newCode(): String = "%04d".format(rng.nextInt(10000))

    private fun randomBytes(n: Int) = ByteArray(n).also(rng::nextBytes)
}

fun ByteArray.toHex(): String = joinToString("") { "%02X".format(it.toInt() and 0xff) }

fun String.hexToBytes(): ByteArray {
    require(length % 2 == 0)
    return ByteArray(length / 2) { i -> substring(2 * i, 2 * i + 2).toInt(16).toByte() }
}
