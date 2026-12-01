package lt.ekdev.learnunlock.data.local

import kotlin.random.Random

/**
 * A random version-4 UUID in lowercase canonical form, e.g.
 * `1b4e28ba-2fa1-4d2e-8b7c-0c3f2a1b9d4e`. (`kotlin.uuid.Uuid` is still experimental in
 * Kotlin 2.0.21.) Used as the idempotency key of a review recorded offline (FR-10).
 */
fun randomUuidV4(random: Random = Random.Default): String {
    val bytes = random.nextBytes(16)
    bytes[6] = ((bytes[6].toInt() and 0x0f) or 0x40).toByte() // version 4
    bytes[8] = ((bytes[8].toInt() and 0x3f) or 0x80).toByte() // RFC 4122 variant
    val hex = "0123456789abcdef"
    return buildString(36) {
        bytes.forEachIndexed { i, b ->
            if (i == 4 || i == 6 || i == 8 || i == 10) append('-')
            append(hex[(b.toInt() shr 4) and 0x0f])
            append(hex[b.toInt() and 0x0f])
        }
    }
}
