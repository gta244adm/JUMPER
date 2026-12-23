package app.pager

import android.Manifest
import android.app.*
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.PowerManager
import android.provider.Settings
import android.webkit.*
import org.json.JSONObject
import org.webrtc.*

private const val SCREEN = 1
private const val FILE = 2

class ShareService : Service() {
    companion object { var ready: (() -> Unit)? = null }
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel("share", "Compartilhamento", NotificationManager.IMPORTANCE_LOW))
        val note = Notification.Builder(this, "share").setContentTitle("PAGER está mostrando sua tela")
            .setSmallIcon(android.R.drawable.ic_menu_share).build()
        if (Build.VERSION.SDK_INT >= 29) {
            var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            if (Build.VERSION.SDK_INT >= 30 &&
                checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
                types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            startForeground(1, note, types)
        } else startForeground(1, note)
        ready?.invoke()
        ready = null
        return START_NOT_STICKY
    }
}

// Mantém o processo vivo para as mensagens chegarem com o app em segundo plano.
class KeepAliveService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel("alive", "Segundo plano", NotificationManager.IMPORTANCE_MIN))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        startForeground(3, Notification.Builder(this, "alive")
            .setContentTitle("PAGER ativo em segundo plano")
            .setSmallIcon(android.R.drawable.ic_dialog_email)
            .setContentIntent(open)
            .build())
        return START_NOT_STICKY
    }
    override fun onTaskRemoved(rootIntent: Intent?) { stopSelf() }
}

private open class Sdp : SdpObserver {
    override fun onCreateSuccess(description: SessionDescription) {}
    override fun onSetSuccess() {}
    override fun onCreateFailure(error: String) {}
    override fun onSetFailure(error: String) {}
}

class MainActivity : Activity() {
    private lateinit var web: WebView
    private val egl by lazy { EglBase.create() }
    private val factory by lazy {
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(applicationContext).createInitializationOptions())
        PeerConnectionFactory.builder()
            .setVideoEncoderFactory(DefaultVideoEncoderFactory(egl.eglBaseContext, true, true))
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(egl.eglBaseContext))
            .createPeerConnectionFactory()
    }
    private var capturer: ScreenCapturerAndroid? = null
    private var helper: SurfaceTextureHelper? = null
    private var source: VideoSource? = null
    private var track: VideoTrack? = null
    private var peer: PeerConnection? = null
    private var files: ValueCallback<Array<Uri>>? = null

    inner class Bridge {
        @JavascriptInterface fun version(): Int = BuildConfig.VERSION_CODE
        @JavascriptInterface fun canNotify(): Boolean =
            getSystemService(NotificationManager::class.java).areNotificationsEnabled()
        @JavascriptInterface fun openNotificationSettings() = runOnUiThread {
            startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
        }
        @JavascriptInterface fun runsInBackground(): Boolean = ignoresBatteryOptimizations()
        @JavascriptInterface fun askBackground() = runOnUiThread { requestBackground() }
        @JavascriptInterface fun openSoundSettings(calls: Boolean) = runOnUiThread {
            val id = createChannel(calls)
            startActivity(Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                .putExtra(Settings.EXTRA_CHANNEL_ID, id))
        }
        @JavascriptInterface fun showNotification(title: String?, body: String?) {
            val manager = getSystemService(NotificationManager::class.java)
            val call = body == "Chamada iniciada"
            val channel = createChannel(call)
            val open = PendingIntent.getActivity(this@MainActivity, 0,
                Intent(this@MainActivity, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            manager.notify((title ?: "PAGER").hashCode(), Notification.Builder(this@MainActivity, channel)
                .setSmallIcon(android.R.drawable.ic_dialog_email)
                .setContentTitle(title ?: "PAGER")
                .setContentText(body ?: "Nova notificação")
                .setContentIntent(open)
                .setCategory(if (call) Notification.CATEGORY_CALL else Notification.CATEGORY_MESSAGE)
                .setStyle(Notification.BigTextStyle().bigText(body ?: "Nova notificação"))
                .setAutoCancel(true)
                .build())
        }
        @JavascriptInterface fun start() = runOnUiThread {
            if (peer == null) startActivityForResult(
                getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent(), SCREEN)
        }
        @JavascriptInterface fun stop() = runOnUiThread { stopShare(false) }
        @JavascriptInterface fun answer(sdp: String) = runOnUiThread {
            peer?.setRemoteDescription(Sdp(), SessionDescription(SessionDescription.Type.ANSWER, sdp))
            Unit
        }
    }

    private fun createChannel(calls: Boolean): String {
        val id = if (calls) "calls" else "messages"
        val channel = NotificationChannel(id, if (calls) "Chamadas" else "Mensagens", NotificationManager.IMPORTANCE_HIGH)
        channel.enableVibration(true)
        if (calls) {
            channel.vibrationPattern = longArrayOf(0, 700, 500, 700, 500, 700)
            channel.setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE),
                android.media.AudioAttributes.Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_NOTIFICATION_RINGTONE).build())
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        return id
    }

    private fun ignoresBatteryOptimizations() =
        getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)

    private fun requestBackground() {
        if (ignoresBatteryOptimizations()) return
        runCatching {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        }
    }

    override fun onRequestPermissionsResult(request: Int, permissions: Array<out String>, results: IntArray) {
        if (request == 1) requestBackground()
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val site = Uri.parse(BuildConfig.PAGER_URL)
        web = WebView(this)
        setContentView(web)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.mediaPlaybackRequiresUserGesture = false
        web.addJavascriptInterface(Bridge(), "PagerAndroid")
        web.webViewClient = object : WebViewClient() {
            // Links de fora abrem no navegador: a ponte nativa só existe para o seu site.
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (request.url.scheme == "https" && request.url.host == site.host) return false
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, request.url)) }
                return true
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest) {
                if (request.origin.host == site.host) request.grant(request.resources) else request.deny()
            }
            override fun onShowFileChooser(view: WebView, callback: ValueCallback<Array<Uri>>,
                                           params: FileChooserParams): Boolean {
                files?.onReceiveValue(null)
                files = callback
                // createIntent() considera só o primeiro tipo aceito: informa todos ao seletor.
                val intent = params.createIntent()
                val types = params.acceptTypes.flatMap { it.split(",") }.map { it.trim() }
                    .filter { "/" in it }.toTypedArray()
                if (types.size > 1) {
                    intent.type = "*/*"
                    intent.putExtra(Intent.EXTRA_MIME_TYPES, types)
                }
                if (runCatching { startActivityForResult(intent, FILE) }.isFailure) {
                    files = null
                    return false
                }
                return true
            }
        }
        requestPermissions(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO,
            Manifest.permission.POST_NOTIFICATIONS), 1)
        startForegroundService(Intent(this, KeepAliveService::class.java))
        web.loadUrl(site.toString())
    }

    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        if (request == FILE) {
            files?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(result, data))
            files = null
        } else if (request == SCREEN) {
            if (result == RESULT_OK && data != null) {
                ShareService.ready = { capture(data) }
                startForegroundService(Intent(this, ShareService::class.java))
            } else js("failed", "Compartilhamento cancelado.")
        }
    }

    private fun size(): Pair<Int, Int> {
        val metrics = resources.displayMetrics
        val scale = minOf(1f, 1280f / maxOf(metrics.widthPixels, metrics.heightPixels))
        return Pair((metrics.widthPixels * scale).toInt() and -2, (metrics.heightPixels * scale).toInt() and -2)
    }

    private fun capture(consent: Intent) {
        try {
            val webrtc = factory
            val textures = SurfaceTextureHelper.create("screen", egl.eglBaseContext).also { helper = it }
            val screen = ScreenCapturerAndroid(consent, object : MediaProjection.Callback() {
                override fun onStop() { runOnUiThread { stopShare(true) } }
            }).also { capturer = it }
            val video = webrtc.createVideoSource(true).also { source = it }
            screen.initialize(textures, applicationContext, video.capturerObserver)
            val (width, height) = size()
            screen.startCapture(width, height, 30)
            connect(webrtc.createVideoTrack("screen", video).also { track = it })
        } catch (error: Exception) {
            stopShare(false)
            js("failed", "Não foi possível capturar a tela: ${error.message}")
        }
    }

    // Conexão local: a tela entra na página como vídeo e a página repassa para a chamada.
    private fun connect(screen: VideoTrack) {
        var sent = false
        fun send() {
            val sdp = peer?.localDescription?.description ?: return
            if (!sent) { sent = true; js("offer", sdp) }
        }
        val config = PeerConnection.RTCConfiguration(emptyList<PeerConnection.IceServer>())
        config.sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
        val connection = factory.createPeerConnection(config, object : PeerConnection.Observer {
            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) {
                if (state == PeerConnection.IceGatheringState.COMPLETE) runOnUiThread { send() }
            }
            override fun onSignalingChange(state: PeerConnection.SignalingState) {}
            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) {}
            override fun onIceConnectionReceivingChange(receiving: Boolean) {}
            override fun onIceCandidate(candidate: IceCandidate) {}
            override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>) {}
            override fun onAddStream(stream: MediaStream) {}
            override fun onRemoveStream(stream: MediaStream) {}
            override fun onDataChannel(channel: DataChannel) {}
            override fun onRenegotiationNeeded() {}
        }) ?: error("PeerConnection não criada")
        peer = connection
        connection.addTrack(screen, listOf("screen"))
        connection.createOffer(object : Sdp() {
            override fun onCreateSuccess(description: SessionDescription) {
                connection.setLocalDescription(Sdp(), description)
            }
        }, MediaConstraints())
        web.postDelayed({ if (peer === connection) send() }, 2000)
    }

    private fun stopShare(notify: Boolean) {
        val active = capturer != null || peer != null
        runCatching { capturer?.stopCapture() }
        capturer?.dispose(); peer?.dispose(); track?.dispose(); source?.dispose(); helper?.dispose()
        capturer = null; peer = null; track = null; source = null; helper = null
        stopService(Intent(this, ShareService::class.java))
        if (notify && active) js("stopped", "")
    }

    private fun js(name: String, argument: String) =
        web.evaluateJavascript("window.pagerNative?.$name(${JSONObject.quote(argument)})", null)

    override fun onConfigurationChanged(config: Configuration) {
        super.onConfigurationChanged(config)
        val (width, height) = size()
        capturer?.changeCaptureFormat(width, height, 30)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() { if (web.canGoBack()) web.goBack() else moveTaskToBack(true) }

    override fun onDestroy() {
        stopShare(false)
        stopService(Intent(this, KeepAliveService::class.java))
        web.destroy()
        super.onDestroy()
    }
}
