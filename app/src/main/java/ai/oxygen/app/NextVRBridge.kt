package ai.oxygen.app

import android.app.Activity
import android.content.Intent
import android.webkit.JavascriptInterface

/**
 * Optional launcher for the separately installed NextVR app.
 *
 * This bridge does not bundle, copy, or modify NextVR source code. It only opens
 * the installed app when the user taps the i VaB entry inside OXYGEN.
 */
class NextVRBridge(private val activity: Activity) {

    @JavascriptInterface
    fun launch(): String {
        val launchIntent = activity.packageManager.getLaunchIntentForPackage("com.nextvr.app")
            ?: return "not_installed"

        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        activity.runOnUiThread {
            try {
                activity.startActivity(launchIntent)
            } catch (_: Exception) {
                // The Web UI receives the launch result and can show a fallback message.
            }
        }
        return "launching"
    }
}
