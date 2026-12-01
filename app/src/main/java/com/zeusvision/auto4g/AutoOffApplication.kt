package com.zeusvision.auto4g

import android.app.Application
import android.content.Context
import android.os.Build
import org.lsposed.hiddenapibypass.HiddenApiBypass

/**
 * Prepares the narrowly scoped platform-Conscrypt access needed by the embedded
 * ADB pairing client. No Shizuku application or root access is used.
 */
object ADBCompatibility {
    @Volatile
    var platformConscryptAccessReady: Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.P
        private set

    fun prepare() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            platformConscryptAccessReady = true
            return
        }

        platformConscryptAccessReady = try {
            // The ADB pairing protocol calls Conscrypt.exportKeyingMaterial.
            // Exempt only this platform class instead of all hidden APIs.
            HiddenApiBypass.addHiddenApiExemptions(
                "Lcom/android/org/conscrypt/Conscrypt;"
            )
        } catch (_: Throwable) {
            false
        }
    }
}

class AutoOffApplication : Application() {
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        ADBCompatibility.prepare()
    }
}
