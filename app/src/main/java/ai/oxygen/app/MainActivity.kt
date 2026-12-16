package ai.oxygen.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONObject

class MainActivity : Activity() {

    companion object {
        const val HOST = "oxygen.chichadivikash571.workers.dev"
        const val FILE_CHOOSER_REQUEST = 4715
        const val WEB_MIC_REQUEST = 4712
        const val BG_MIC_REQUEST = 4713
        const val BG_NOTIFY_REQUEST = 4714
        const val EXTRA_REMINDER_TEXT = "oxygen_reminder_text"
        const val EXTRA_SCHEDULED_CALL_ID = "oxygen_scheduled_call_id"
        const val EXTRA_SCHEDULED_CALL_CONTEXT = "oxygen_scheduled_call_context"
        const val EXTRA_SCHEDULED_CALL_TITLE = "oxygen_scheduled_call_title"
    }

    private lateinit var web: WebView
    private var voice: NativeVoice? = null
    private var pendingWebPermission: PermissionRequest? = null
    private var pendingWebResources: Array<String> = emptyArray()
    private var pendingFileCallback: android.webkit.ValueCallback<Array<Uri>>? = null
    private var pageReady = false
    private var assistPending = false
    private var pendingReminderText: String? = null
    private var pendingScheduledCall: Triple<String, String, String>? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        web = WebView(this)
        setContentView(web)
        assistPending = isAssist(intent)
        pendingReminderText = intent?.getStringExtra(EXTRA_REMINDER_TEXT)
        readScheduledCall(intent)

        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.mediaPlaybackRequiresUserGesture = false

        // Only the trusted OXYGEN origin may request microphone or camera access.
        web.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest) {
                runOnUiThread { handleWebPermission(request) }
            }

            // Required for HTML file inputs inside Android WebView.
            override fun onShowFileChooser(
                webView: WebView,
                filePathCallback: android.webkit.ValueCallback<Array<Uri>>,
                fileChooserParams: WebChromeClient.FileChooserParams
            ): Boolean {
                pendingFileCallback?.onReceiveValue(null)
                pendingFileCallback = filePathCallback
                return try {
                    startActivityForResult(fileChooserParams.createIntent(), FILE_CHOOSER_REQUEST)
                    true
                } catch (_: Exception) {
                    pendingFileCallback?.onReceiveValue(null)
                    pendingFileCallback = null
                    false
                }
            }
        }

        web.webViewClient = object : WebViewClient() {
            // Only the OXYGEN site stays inside the app; any other link opens in the normal browser.
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (request.url.host == HOST) return false
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, request.url))
                } catch (_: Exception) {
                }
                return true
            }

            // Inside the app only: load the background and device-control controls from the website.
            override fun onPageFinished(view: WebView, url: String?) {
                super.onPageFinished(view, url)
                if (url != null && Uri.parse(url).host == HOST) {
                    view.evaluateJavascript(
                        "(function(){if(window.__oxBg)return;window.__oxBg=1;" +
                            "var s=document.createElement('script');s.src='/background.js';" +
                            "document.head.appendChild(s);" +
                            "var d=document.createElement('script');d.src='/device.js';" +
                            "document.head.appendChild(d);})()",
                        null
                    )
                    pageReady = true
                    deliverPendingReminder()
                    deliverPendingScheduledCall()
                    if (assistPending) {
                        assistPending = false
                        view.postDelayed({ runAssist() }, 1800)
                    }
                }
            }
        }

        val nativeVoice = NativeVoice(this, web)
        voice = nativeVoice
        web.addJavascriptInterface(nativeVoice, "OxygenNative")
        web.addJavascriptInterface(BackgroundBridge(this), "OxygenBackground")
        web.addJavascriptInterface(DeviceBridge(this), "OxygenDevice")
        web.addJavascriptInterface(PushBridge(this), "OxygenPush")
        web.addJavascriptInterface(ReminderBridge(this), "OxygenReminders")

        if (savedInstanceState != null) {
            web.restoreState(savedInstanceState)
        } else {
            web.loadUrl("https://$HOST")
        }
    }

    private fun isAssist(i: Intent?): Boolean = i?.action == Intent.ACTION_ASSIST

    /** Asks the OXYGEN page to start listening (used when you open OXYGEN with the assistant gesture). */
    private fun runAssist() {
        web.evaluateJavascript("window.oxygenAssist && window.oxygenAssist()", null)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        pendingReminderText = intent?.getStringExtra(EXTRA_REMINDER_TEXT) ?: pendingReminderText
        readScheduledCall(intent)
        if (pendingScheduledCall != null) {
            // Accepted calls may arrive while scheduler.html is displayed. Load chat first.
            pageReady = false
            web.loadUrl("https://$HOST/index.html")
        } else if (pageReady) {
            deliverPendingReminder()
        }
        if (isAssist(intent)) {
            if (pageReady) web.postDelayed({ runAssist() }, 400) else assistPending = true
        }
    }

    private fun readScheduledCall(intent: Intent?) {
        val id = intent?.getStringExtra(EXTRA_SCHEDULED_CALL_ID) ?: return
        pendingScheduledCall = Triple(id, intent.getStringExtra(EXTRA_SCHEDULED_CALL_TITLE).orEmpty(), intent.getStringExtra(EXTRA_SCHEDULED_CALL_CONTEXT).orEmpty())
    }

    private fun deliverPendingScheduledCall() {
        val call = pendingScheduledCall ?: return
        if (!pageReady) return
        pendingScheduledCall = null
        val id = JSONObject.quote(call.first)
        val title = JSONObject.quote(call.second)
        val context = JSONObject.quote(call.third)
        val spokenReason = if (call.third.isBlank()) {
            "Your scheduled reminder is ${call.second}. The reminder details were not included in the synced call data."
        } else {
            "Your scheduled reminder is ${call.second}. You asked me to remind you about: ${call.third}."
        }
        val greeting = JSONObject().put("segments", org.json.JSONArray().put(
            JSONObject().put("lang", "en-GB").put("text",
                "Hello. This is OXYGEN. $spokenReason I am opening your chat now so you can reply.")
        ))
        voice?.speak(greeting.toString(), "scheduled-call-greeting-${call.first}")
        val prompt = JSONObject.quote(
            "I accepted my scheduled OXYGEN reminder. Reminder title: ${call.second}. Reminder details/instruction: ${call.third}. First, briefly tell me why you called and repeat the reminder clearly. Then help me with it and wait for my reply."
        )
        web.postDelayed({
            web.evaluateJavascript("(function(){var input=document.getElementById('input');var send=document.getElementById('send');var form=document.getElementById('form');if(!input||!send||!form){console.error('OXYGEN scheduled call: chat controls not found');return;}input.value=$prompt;input.dispatchEvent(new Event('input',{bubbles:true}));if(form.requestSubmit){form.requestSubmit(send);}else{send.click();}})()", null)
        }, 1800)
    }

    private fun deliverPendingReminder() {
        val text = pendingReminderText ?: return
        if (!pageReady) return
        pendingReminderText = null
        val encoded = JSONObject.quote(text)
        web.evaluateJavascript("window.oxygenShowReminder && window.oxygenShowReminder($encoded)", null)
    }

    private fun handleWebPermission(request: PermissionRequest) {
        val requested = request.resources.toSet()
        val supported = setOf(
            PermissionRequest.RESOURCE_AUDIO_CAPTURE,
            PermissionRequest.RESOURCE_VIDEO_CAPTURE
        )
        if (request.origin.host != HOST || requested.isEmpty() || !supported.containsAll(requested)) {
            request.deny()
            return
        }

        val runtimePermissions = mutableListOf<String>()
        if (PermissionRequest.RESOURCE_AUDIO_CAPTURE in requested &&
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
        ) {
            runtimePermissions.add(Manifest.permission.RECORD_AUDIO)
        }
        if (PermissionRequest.RESOURCE_VIDEO_CAPTURE in requested &&
            checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED
        ) {
            runtimePermissions.add(Manifest.permission.CAMERA)
        }

        if (runtimePermissions.isEmpty()) {
            request.grant(request.resources)
        } else {
            pendingWebPermission = request
            pendingWebResources = request.resources
            requestPermissions(runtimePermissions.toTypedArray(), WEB_MIC_REQUEST)
        }
    }

    /** Asks for the microphone and notification permissions if needed, then starts the background service. */
    fun startBackgroundFlow() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), BG_MIC_REQUEST)
            return
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), BG_NOTIFY_REQUEST)
            return
        }
        launchService()
    }

    private fun launchService() {
        try {
            OxygenService.start(this)
        } catch (_: Exception) {
        }
        notifyBackgroundChanged()
    }

    fun notifyBackgroundChanged() {
        runOnUiThread {
            web.evaluateJavascript("window.oxygenBackgroundChanged && window.oxygenBackgroundChanged()", null)
        }
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == FILE_CHOOSER_REQUEST) {
            val callback = pendingFileCallback
            pendingFileCallback = null
            if (callback != null) {
                val results = if (resultCode == RESULT_OK) {
                    WebChromeClient.FileChooserParams.parseResult(resultCode, data)
                } else null
                callback.onReceiveValue(results)
            }
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        val granted = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
        when (requestCode) {
            WEB_MIC_REQUEST -> {
                val req = pendingWebPermission
                val resources = pendingWebResources
                pendingWebPermission = null
                pendingWebResources = emptyArray()
                if (req != null) {
                    val allGranted = grantResults.isNotEmpty() &&
                        grantResults.all { it == PackageManager.PERMISSION_GRANTED }
                    if (allGranted) req.grant(resources) else req.deny()
                }
            }
            BG_MIC_REQUEST -> if (granted) startBackgroundFlow() else notifyBackgroundChanged()
            BG_NOTIFY_REQUEST -> launchService()   // runs even if notifications were declined
            else -> voice?.onPermissionResult(requestCode, granted)
        }
    }

    override fun onResume() {
        super.onResume()
        notifyBackgroundChanged()
        web.evaluateJavascript("window.oxygenDeviceChanged && window.oxygenDeviceChanged()", null)
        deliverPendingReminder()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        web.saveState(outState)
    }

    override fun onDestroy() {
        voice?.destroy()
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (web.canGoBack()) web.goBack() else super.onBackPressed()
    }
}
