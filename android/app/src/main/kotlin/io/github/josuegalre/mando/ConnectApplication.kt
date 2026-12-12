// Modified for Mando from vmd1/gossip.
package io.github.josuegalre.mando

import android.app.Application
import io.github.josuegalre.mando.crypto.IdentityKeyStore
import org.lsposed.hiddenapibypass.HiddenApiBypass

/** Application entry point: makes sure this device's stable identity (UUID + Ed25519 /
 *  X25519 keypairs) exists before anything else runs. */
class ConnectApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        IdentityKeyStore.ensureInitialized(this)
        // The hidden APIs Gossip reaches through Shizuku: Instant Hotspot's (IWifiManager.getSoftApConfiguration,
        // ITetheringConnector; Android 17 blocks them outright, so the hotspot came on without its SSID and password) and
        // the background clipboard read and change listener (IClipboard, IOnPrimaryClipChangedListener). One call for all:
        // Android warns that a second one may be ignored.
        runCatching {
            HiddenApiBypass.addHiddenApiExemptions("Landroid/net/", "Landroid/content/IClipboard", "Landroid/content/IOnPrimaryClipChangedListener")
        }
    }
}
