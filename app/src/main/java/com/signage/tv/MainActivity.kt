package com.signage.tv

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.View
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import kotlin.random.Random

@UnstableApi
class MainActivity : AppCompatActivity() {

    private lateinit var storage: Storage
    private lateinit var net: Net
    private lateinit var api: SupabaseApi
    private lateinit var resolver: Resolver
    private lateinit var otaUpdater: OtaUpdater

    private lateinit var playerView: PlayerView
    private lateinit var imageView: ImageView
    private lateinit var webView: WebView
    private lateinit var messageBox: View
    private lateinit var messageProgress: ProgressBar
    private lateinit var messageTitle: TextView
    private lateinit var messageSub: TextView
    private lateinit var offlineBadge: TextView

    private var player: ExoPlayer? = null

    private var active: Active? = null
    private var runnerJob: Job? = null
    private var showingMedia = false
    private var playbackState = "idle"
    private var currentMediaId: Long? = null
    private var currentScheduleId: Long? = null
    private var ip: String? = null
    private var orgDisplayMode: String = Config.DEFAULT_DISPLAY_MODE
    private var latestOtaRelease: OtaRelease? = null

    @Volatile private var ytSignal: ((String) -> Unit)? = null
    @Volatile private var ytId: String? = null

    private fun log(msg: String) = Log.i("SIGNAGE", msg)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_main)
        hideSystemBars()

        playerView = findViewById(R.id.playerView)
        imageView = findViewById(R.id.imageView)
        webView = findViewById(R.id.webView)
        messageBox = findViewById(R.id.messageBox)
        messageProgress = findViewById(R.id.messageProgress)
        messageTitle = findViewById(R.id.messageTitle)
        messageSub = findViewById(R.id.messageSub)
        offlineBadge = findViewById(R.id.offlineBadge)
        setupWebView()

        val app = application as SignageApp
        storage = app.storage
        orgDisplayMode = storage.loadDisplayMode()
        net = Net(app.sharedClient)
        api = SupabaseApi(app.sharedClient)
        resolver = Resolver(storage, net)
        otaUpdater = OtaUpdater(applicationContext, app.sharedClient, storage.deviceId)

        KeepAliveService.start(applicationContext, bringToFront = false)
        applyDisplayMode(orgDisplayMode)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { /* app quảng cáo không thoát bằng nút Back */ }
        })

        log("Mã thiết bị: ${storage.deviceId} | v${Config.APP_VERSION}")
        showConnecting()
        lifecycleScope.launch { internetLoop() }
        lifecycleScope.launch { heartbeatLoop() }
        lifecycleScope.launch { otaLoop() }
        lifecycleScope.launch { scheduler() }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    override fun onDestroy() {
        player?.release()
        player = null
        webView.destroy()
        super.onDestroy()
    }

    private fun hideSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val c = WindowInsetsControllerCompat(window, window.decorView)
        c.hide(WindowInsetsCompat.Type.systemBars())
        c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }

    private fun applyDisplayMode(mode: String?) {
        val resolved = when (mode?.lowercase()) {
            "zoom", "crop", "cover" -> "zoom"
            else -> "fit"
        }
        playerView.resizeMode = if (resolved == "zoom") {
            AspectRatioFrameLayout.RESIZE_MODE_ZOOM
        } else {
            AspectRatioFrameLayout.RESIZE_MODE_FIT
        }
        imageView.scaleType = if (resolved == "zoom") {
            ImageView.ScaleType.CENTER_CROP
        } else {
            ImageView.ScaleType.FIT_CENTER
        }
    }

    private fun showView(v: View) {
        playerView.visibility = if (v === playerView) View.VISIBLE else View.GONE
        imageView.visibility = if (v === imageView) View.VISIBLE else View.GONE
        webView.visibility = if (v === webView) View.VISIBLE else View.GONE
        messageBox.visibility = if (v === messageBox) View.VISIBLE else View.GONE
    }

    private fun showMessage(title: String, sub: String, spinner: Boolean) {
        messageTitle.text = title
        messageSub.text = sub
        messageProgress.visibility = if (spinner) View.VISIBLE else View.GONE
        showView(messageBox)
    }

    private fun stopPlayback() {
        player?.stop()
        player?.clearMediaItems()
        webView.loadUrl("about:blank")
        imageView.setImageDrawable(null)
        ytSignal = null
    }

    private fun resetPlayback() {
        runnerJob?.cancel()
        runnerJob = null
        stopPlayback()
        active = null
        showingMedia = false
        playbackState = "idle"
        currentMediaId = null
        currentScheduleId = null
    }

    private fun showConnecting() { resetPlayback(); showMessage("", "", true) }

    private fun showLocked() {
        resetPlayback()
        val overlayHint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && !Settings.canDrawOverlays(this)) {
            "\nLưu ý: Bật quyền 'Hiển thị trên ứng dụng khác' để tự mở khi bật nguồn."
        } else ""
        showMessage(
            "Thiết bị chưa được cấp quyền.\nVui lòng liên hệ quản trị viên để kích hoạt.",
            "Mã thiết bị: ${storage.deviceId}$overlayHint",
            false,
        )
    }

    private fun showIdle(msg: String) {
        resetPlayback()
        showMessage(msg, "Mã thiết bị: ${storage.deviceId}", false)
    }

    private fun showWaiting(msg: String?) = showMessage(
        "Chưa có nội dung. Vui lòng kết nối Internet.\nỨng dụng sẽ tự thử lại.",
        if (msg != null) "Chi tiết lỗi: $msg" else "",
        false,
    )

    private suspend fun runner(act: Active) {
        while (true) {
            if (act.items.none { it.ready }) { delay(500); continue }
            val t0 = SystemClock.elapsedRealtime()
            val single = act.items.size == 1
            for (item in act.items) {
                if (!item.ready) continue
                try {
                    playItem(item, single || item.forever)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    ErrorReporter.report("PLAYBACK", "${item.title}: ${e.message}")
                    delay(1000)
                }
            }
            if (SystemClock.elapsedRealtime() - t0 < 1000) delay(1000)
        }
    }

    private suspend fun playItem(item: Item, single: Boolean) {
        log("Phát [${item.position}] ${item.mediaType}: ${item.title.ifEmpty { item.url }}")
        currentMediaId = item.mediaId
        showingMedia = true
        applyDisplayMode(item.resizeMode ?: orgDisplayMode)
        when (item.mediaType) {
            "video" -> playVideo(item, single)
            "image" -> playImage(item, single)
            "youtube" -> playYoutube(item, single)
        }
    }

    private fun limitMs(item: Item): Long {
        val sec = when (item.mediaType) {
            "video", "youtube" -> item.durationSec ?: Config.MAX_WAIT_SEC
            else -> item.durationSec ?: Config.DEFAULT_IMAGE_SEC
        }
        return (sec * 1000).toLong()
    }

    private suspend fun waitForNetwork() {
        while (!withContext(Dispatchers.IO) { net.ping() }) delay(3000)
    }

    private fun ensurePlayer(): ExoPlayer {
        player?.let { return it }
        val p = ExoPlayer.Builder(this).build()
        if (Config.MUTED) p.volume = 0f
        playerView.player = p
        player = p
        return p
    }

    private suspend fun playVideo(item: Item, single: Boolean) {
        val path = item.path
        if (!item.stream && (path == null || !path.exists())) { item.ready = false; return }
        val p = ensurePlayer()
        val source = if (item.stream) item.url else Uri.fromFile(path!!).toString()
        var attempts = 0

        while (true) {
            val done = CompletableDeferred<String>()
            val listener = object : Player.Listener {
                override fun onPlaybackStateChanged(state: Int) {
                    if (state == Player.STATE_BUFFERING) playbackState = "loading"
                    if (state == Player.STATE_ENDED) done.complete("ended")
                }
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    if (isPlaying) { playbackState = "playing"; attempts = 0 }
                }
                override fun onPlayerError(error: PlaybackException) {
                    ErrorReporter.report("EXOPLAYER", "${error.errorCodeName}: ${error.message}")
                    playbackState = "error"
                    done.complete("error")
                }
            }
            p.addListener(listener)
            try {
                showView(playerView)
                p.repeatMode = if (single || item.durationSec != null) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
                p.setMediaItem(MediaItem.fromUri(source))
                p.prepare()
                p.playWhenReady = true
                playbackState = "loading"

                val result = if (single) done.await() else withTimeoutOrNull(limitMs(item)) { done.await() }
                if (result == "ended" || result == null) return
            } finally {
                p.removeListener(listener)
                p.stop()
            }

            attempts++
            if (item.stream) {
                waitForNetwork()
            } else {
                ErrorReporter.report("VIDEO_LOCAL", "File hỏng, xóa để tải lại: ${item.title}")
                item.ready = false
                path?.delete()
                return
            }
            if (attempts >= Config.MAX_RETRIES_BEFORE_SKIP) {
                if (!single) return
                attempts = 0
            }
            delay(Config.STREAM_RETRY_WAIT_MS)
        }
    }

    private suspend fun playImage(item: Item, single: Boolean) {
        val f = item.path
        val bmp = if (f != null && f.exists()) withContext(Dispatchers.IO) { decodeScaled(f) } else null
        if (bmp == null) {
            ErrorReporter.report("IMAGE", "Không giải mã được ảnh: ${item.title}")
            item.ready = false
            f?.delete()
            return
        }
        imageView.setImageBitmap(bmp)
        showView(imageView)
        playbackState = "playing"
        if (single) awaitCancellation() else delay(limitMs(item))
    }

    private fun decodeScaled(f: File, reqW: Int = 1920, reqH: Int = 1080): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, bounds)
        var s = 1
        while (bounds.outWidth / (s * 2) >= reqW && bounds.outHeight / (s * 2) >= reqH) s *= 2
        return BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = s })
    }

    private suspend fun playYoutube(item: Item, single: Boolean) {
        val id = youtubeId(item.url)
        if (id == null) {
            ErrorReporter.report("YOUTUBE", "URL không hợp lệ: ${item.url}")
            return
        }

        try {
            while (true) {
                val done = CompletableDeferred<String>()
                ytId = id
                ytSignal = { tag -> done.complete(tag) }
                playbackState = "loading"
                showView(webView)
                val mode = (item.resizeMode ?: orgDisplayMode).lowercase()
                val loopParam = if (single || item.durationSec != null) "&loop=1" else ""
                webView.loadUrl("${Config.YT_PAGE}?v=$id&mode=$mode$loopParam")

                val result = if (single) done.await() else withTimeoutOrNull(limitMs(item)) { done.await() }
                ytSignal = null

                if (!single) return
                if (result == "error") {
                    ErrorReporter.report("YOUTUBE", "Lỗi phát YouTube id=$id")
                    waitForNetwork()
                    delay(Config.STREAM_RETRY_WAIT_MS)
                }
            }
        } finally {
            ytSignal = null
            webView.loadUrl("about:blank")
        }
    }

    private fun youtubeId(url: String): String? =
        Regex("""(?:youtu\.be/|youtube\.com/(?:watch\?(?:.*&)?v=|embed/|shorts/|live/))([A-Za-z0-9_-]{11})""")
            .find(url)?.groupValues?.get(1)

    inner class YtBridge {
        @JavascriptInterface
        fun signal(tag: String) { ytSignal?.invoke(tag) }
    }

    @SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
    private fun setupWebView() {
        webView.setBackgroundColor(0xFF000000.toInt())
        webView.isFocusable = false
        webView.setOnTouchListener { _, _ -> true }
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
        }
        webView.addJavascriptInterface(YtBridge(), "Android")
        webView.webViewClient = object : WebViewClient() {
            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                val id = ytId ?: return
                if (url == null || !url.contains("v=$id")) return
                if (url.contains("#ended")) ytSignal?.invoke("ended")
                else if (url.contains("#error")) ytSignal?.invoke("error")
            }
            override fun onPageFinished(view: WebView?, url: String?) {
                if (url != null && url.contains("v=")) playbackState = "playing"
            }
            override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
                if (request != null && request.isForMainFrame) {
                    ErrorReporter.report("WEBVIEW", "${error?.description}")
                    ytSignal?.invoke("error")
                }
            }
        }
    }

    private suspend fun internetLoop() {
        var fails = 0
        while (true) {
            val ok = withContext(Dispatchers.IO) { net.ping() }
            fails = if (ok) 0 else fails + 1
            offlineBadge.visibility = if (fails >= 2) View.VISIBLE else View.GONE
            delay(Config.INTERNET_CHECK_INTERVAL_MS)
        }
    }

    private suspend fun heartbeatLoop() {
        while (true) {
            try {
                if (ip == null) ip = withContext(Dispatchers.IO) { net.getIp() }
                val media = if (showingMedia) currentMediaId else null
                val sched = if (showingMedia) currentScheduleId else null
                val state = playbackState
                val lastErr = ErrorReporter.current()
                withContext(Dispatchers.IO) {
                    api.heartbeat(
                        deviceId = storage.deviceId,
                        ip = ip,
                        mediaId = media,
                        scheduleId = sched,
                        playbackState = state,
                        appVersion = Config.APP_VERSION,
                        lastError = lastErr,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("Heartbeat lỗi: $e")
            }
            delay(Config.HEARTBEAT_INTERVAL_MS)
        }
    }

    private suspend fun otaLoop() {
        delay(15_000L)
        while (true) {
            try {
                otaUpdater.checkAndApplyIfNeeded(latestOtaRelease)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ErrorReporter.report("OTA", "${e.message}")
            }
            delay(Config.OTA_CHECK_INTERVAL_MS)
        }
    }

    private var registered = false

    private suspend fun checkAccess(): String {
        var status = withContext(Dispatchers.IO) { api.getStatus(storage.deviceId) }
        if (status == "approved") { storage.setApproved(true); return "allow" }
        if (status == "missing") {
            if (!registered) {
                try {
                    withContext(Dispatchers.IO) { api.registerDevice(storage.deviceId) }
                    registered = true
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    ErrorReporter.report("REGISTER", "${e.message}")
                }
            }
            status = "pending"
        }
        if (status == "pending") { storage.setApproved(false); return "denied" }
        return if (storage.isApproved()) "allow" else "waiting"
    }

    private fun startActive(a: Active, scheduleId: Long) {
        runnerJob?.cancel()
        active = a
        currentScheduleId = scheduleId
        runnerJob = lifecycleScope.launch { runner(a) }
    }

    private suspend fun scheduler() {
        var gateShown: String? = null
        while (true) {
            var lastError: String? = null

            val access = checkAccess()
            if (access != "allow") {
                if (gateShown != access) {
                    if (access == "denied") showLocked() else showConnecting()
                    gateShown = access
                }
                delay(Config.GATE_CHECK_INTERVAL_MS)
                continue
            }
            gateShown = null

            try {
                val runtimeCfg = withContext(Dispatchers.IO) { api.getRuntimeConfig(storage.deviceId) }
                if (runtimeCfg != null) {
                    runtimeCfg.timezone?.let {
                        ServerClock.setTimezone(it)
                        storage.saveOrgTimezone(it)
                    }
                    runtimeCfg.displayMode?.let {
                        orgDisplayMode = it
                        storage.saveDisplayMode(it)
                        applyDisplayMode(it)
                    }
                    latestOtaRelease = runtimeCfg.ota
                }

                var schedules: List<Schedule>
                var fromServer = false
                try {
                    val raw = withContext(Dispatchers.IO) { api.getSchedulesRaw(storage.deviceId) }
                    schedules = Schedules.parse(raw)
                    fromServer = true
                    storage.saveScheduleCache(raw)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    lastError = "${e.javaClass.simpleName}: ${e.message}"
                    ErrorReporter.report("SCHEDULE_FETCH", lastError)
                    val cached = storage.loadScheduleCache()?.let { runCatching { Schedules.parse(it) }.getOrNull() }
                    schedules = cached ?: throw e
                }

                if (!ServerClock.isClockReliable()) {
                    showWaiting("Đang chờ đồng bộ giờ chuẩn từ server...")
                } else if (schedules.isEmpty()) {
                    if (fromServer) showIdle("Nhóm thiết bị này chưa có lịch phát.")
                } else {
                    val sched = ScheduleLogic.pick(schedules)
                    if (sched == null) {
                        if (fromServer || active != null) showIdle("Hiện không có lịch phát vào khung giờ này.")
                    } else {
                        val new = Active(sched.scheduleId, sched.playlistId, sched.items)
                        val cur = active
                        if (cur != null && cur.signature == new.signature) {
                            currentScheduleId = sched.scheduleId
                            resolver.resolveAll(cur.items, isColdStart = false)
                        } else if (cur == null) {
                            showConnecting()
                            startActive(new, sched.scheduleId)
                            resolver.resolveAll(new.items, isColdStart = true)
                        } else {
                            resolver.resolveAll(new.items, isColdStart = false)
                            startActive(new, sched.scheduleId)
                        }
                        storage.cleanup(resolver.allMediaPaths(schedules))
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = "${e.javaClass.simpleName}: ${e.message}"
                ErrorReporter.report("SCHEDULER", lastError)
            }

            val a = active
            if (!showingMedia && (a == null || a.items.none { it.ready })) {
                if (lastError != null || a != null) showWaiting(lastError ?: "Chưa tải được nội dung")
            }

            val pollJitter = Random.nextLong(-Config.POLL_JITTER_MAX_MS, Config.POLL_JITTER_MAX_MS + 1)
            delay((Config.CHECK_INTERVAL_MS + pollJitter).coerceAtLeast(10_000L))
        }
    }
}
