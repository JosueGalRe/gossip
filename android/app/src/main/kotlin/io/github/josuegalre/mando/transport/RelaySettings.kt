// Modified for Mando from vmd1/gossip.
package io.github.josuegalre.mando.transport

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import uniffi.gossip_ffi.RelayConfig
import uniffi.gossip_ffi.relayConfigNextChangedAt
import uniffi.gossip_ffi.relayConfigSupersedes

/** Publish the switch and server together: a peer can change both in a single edit. */
class RelaySettings(private val prefs: SharedPreferences, private val now: () -> Long = System::currentTimeMillis) {
    private val _config: MutableStateFlow<RelayConfig>
    val config: StateFlow<RelayConfig> get() = _config

    init {
        val saved = prefs.getString(KEY_CUSTOM_URL, "").orEmpty()
        val origin = normalized(saved)
        val wasEnabled = prefs.getBoolean(KEY_ENABLED, false)
        // Don't publish a legacy opt-in or a malformed address as a request to clear another device's server.
        val unusable = origin == null && (wasEnabled || saved.isNotEmpty())
        val changedAt = if (unusable) 0L else prefs.getLong(KEY_CHANGED_AT, 0L)
        _config = MutableStateFlow(RelayConfig(wasEnabled && origin != null, origin, changedAt))
    }

    /** Called after a local edit or an adoption, so the transport can publish the `relay.config` slot. */
    @Volatile var onChange: ((RelayConfig) -> Unit)? = null

    private fun normalized(url: String): String? =
        (RelayEndpointPolicy.normalizeOrigin(url) as? RelayEndpointPolicy.Result.Ok)?.origin

    fun setEnabled(value: Boolean) {
        val snapshot = synchronized(this) {
            val current = config.value
            if (value == current.enabled || value && current.customUrl == null) return
            save(current.copy(enabled = value, changedAt = relayConfigNextChangedAt(now(), current.changedAt)))
        }
        onChange?.invoke(snapshot)
    }

    fun setCustomUrl(value: String) {
        val origin = if (value.isEmpty()) null else normalized(value) ?: return
        val snapshot = synchronized(this) {
            val current = config.value
            if (origin == current.customUrl) return
            save(RelayConfig(current.enabled && origin != null, origin, relayConfigNextChangedAt(now(), current.changedAt)))
        }
        onChange?.invoke(snapshot)
    }

    private fun save(next: RelayConfig): RelayConfig {
        prefs.edit().putBoolean(KEY_ENABLED, next.enabled).putString(KEY_CUSTOM_URL, next.customUrl.orEmpty())
            .putLong(KEY_CHANGED_AT, next.changedAt).apply()
        _config.value = next
        return next
    }

    /**
     * Adopts a newer choice from a paired device. Keeps the peer's timestamp (so re-applying it, or hearing it echoed back,
     * changes nothing) and never bumps `changedAt` itself. Returns whether anything changed.
     */
    fun adopt(incoming: RelayConfig): Boolean {
        // Older clients can enable a directory-selected relay without specifying a server.
        val origin = incoming.customUrl?.let { normalized(it) ?: return false }
        if (incoming.enabled && origin == null) return false
        val next = incoming.copy(customUrl = origin)
        synchronized(this) {
            if (!relayConfigSupersedes(next, config.value)) return false
            save(next)
        }
        onChange?.invoke(next)
        return true
    }

    companion object {
        private const val PREFS_NAME = "relay_settings"
        private const val KEY_ENABLED = "relay_enabled"
        private const val KEY_CUSTOM_URL = "relay_custom_url"
        private const val KEY_CHANGED_AT = "relay_changed_at"

        @Volatile private var instance: RelaySettings? = null

        fun getInstance(context: Context): RelaySettings = instance ?: synchronized(this) {
            instance ?: RelaySettings(
                context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            ).also { instance = it }
        }
    }
}

/**
 * Persists the mesh topic secret and epoch the engine reports (`TopicChanged`). The secret decides who can find this
 * mesh on the relay, so it lives in an [EncryptedSharedPreferences] file (Android Keystore master key) like the identity
 * keys. It is never logged.
 */
class RelayTopicStore(private val prefs: SharedPreferences) {
    class Topic(val secret: ByteArray, val epoch: Long)

    fun load(): Topic? {
        val encoded = prefs.getString(KEY_SECRET, null) ?: return null
        val secret = runCatching { java.util.Base64.getDecoder().decode(encoded) }.getOrNull() ?: return null
        if (secret.size != 32 || !prefs.contains(KEY_EPOCH)) return null
        return Topic(secret, prefs.getLong(KEY_EPOCH, 0))
    }

    /** Synchronous commit: the secret must be on disk before the engine moves on. */
    fun save(secret: ByteArray, epoch: Long): Boolean = prefs.edit()
        .putString(KEY_SECRET, java.util.Base64.getEncoder().encodeToString(secret))
        .putLong(KEY_EPOCH, epoch)
        .commit()

    companion object {
        private const val PREFS_FILE = "connect_relay_topic"
        private const val KEY_SECRET = "topic_secret"
        private const val KEY_EPOCH = "topic_epoch"

        @Volatile private var instance: RelayTopicStore? = null

        fun getInstance(context: Context): RelayTopicStore = instance ?: synchronized(this) {
            instance ?: build(context.applicationContext).also { instance = it }
        }

        private fun build(context: Context): RelayTopicStore {
            val masterKey = MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
            val prefs = EncryptedSharedPreferences.create(
                context, PREFS_FILE, masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
            return RelayTopicStore(prefs)
        }
    }
}
