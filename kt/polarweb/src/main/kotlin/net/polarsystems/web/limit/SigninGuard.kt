package net.polarsystems.web.limit

import net.polarsystems.web.db.Limits
import net.polarsystems.web.db.Store
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

const val DEVICE_COOKIE = "__Host-ps_device"
val DEVICE_COOKIE_MAX_AGE_SECS: Long get() = net.polarsystems.web.config.WEB_TUNING["signin.device_days"] * 86_400

class DeviceId(val bytes: ByteArray) {
    override fun equals(other: Any?) = other is DeviceId && bytes.contentEquals(other.bytes)
    override fun hashCode() = bytes.contentHashCode()
}

sealed interface GuardDecision {
    data class Proceed(val trustedDevice: DeviceId?) : GuardDecision
    data class Refuse(val retryAfterSecs: Long) : GuardDecision
}

/**
 * The OWASP device-cookie pattern. A cookie is `base64url(deviceId(16) || SHA-256(accountId)[0..8] ||
 * HMAC-SHA-256(deviceKey, deviceId || accountId)[0..16])` and counts only for its own account, only while the device
 * row exists. All state lives in the database, so locks survive a restart.
 */
class SigninGuard(store: Store, private val clock: () -> Long, deviceKey: ByteArray) {
    private val limits = Limits(store)
    private val key = SecretKeySpec(deviceKey.copyOf(), "HmacSHA256")
    private val random = SecureRandom()

    fun check(accountId: ByteArray?, deviceCookie: String?): GuardDecision {
        if (accountId == null) return GuardDecision.Proceed(null)
        val now = clock()
        val cookieDevice = deviceCookie?.let { verify(it, accountId) }
        val deviceLock = cookieDevice?.let { limits.deviceLockedUntil(it.bytes, accountId, now) } // one query; null = no such device
        val device = if (deviceLock != null) cookieDevice else null
        val lockedUntil = deviceLock ?: limits.untrustedLockedUntil(accountId, now)
        return if (lockedUntil > now) GuardDecision.Refuse((lockedUntil - now + 999) / 1000) else GuardDecision.Proceed(device)
    }

    fun recordFailure(accountId: ByteArray, trustedDevice: DeviceId?) {
        if (trustedDevice != null) limits.failDevice(trustedDevice.bytes, accountId, clock()) else limits.failUntrusted(accountId, clock())
    }

    /** Returns the cookie value to set (new device, or the trusted one refreshed). Only a trusted sign-in resets the untrusted counter. */
    fun recordSuccess(accountId: ByteArray, trustedDevice: DeviceId?): String {
        val device = trustedDevice ?: DeviceId(ByteArray(16).also(random::nextBytes))
        if (trustedDevice != null) limits.succeedTrusted(device.bytes, accountId, clock()) else limits.addDevice(device.bytes, accountId, clock())
        return sign(device, accountId)
    }

    /** True at most once per hour per account. */
    fun lockMailDue(accountId: ByteArray): Boolean = limits.lockMailDue(accountId, clock())

    private fun mac(device: ByteArray, account: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").apply { init(key) }.run { update(device); doFinal(account) }.copyOf(16)

    private fun accountTag(account: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(account).copyOf(8)

    private fun sign(device: DeviceId, account: ByteArray): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(device.bytes + accountTag(account) + mac(device.bytes, account))

    private fun verify(cookie: String, account: ByteArray): DeviceId? {
        val raw = try { Base64.getUrlDecoder().decode(cookie) } catch (_: IllegalArgumentException) { return null }
        if (raw.size != 40) return null
        val id = raw.copyOfRange(0, 16)
        // Both comparisons always run, then combine, so the outcome does not depend on which part differs.
        val tagOk = MessageDigest.isEqual(raw.copyOfRange(16, 24), accountTag(account))
        val macOk = MessageDigest.isEqual(raw.copyOfRange(24, 40), mac(id, account))
        return if (tagOk and macOk) DeviceId(id) else null
    }
}
