package com.signage.tv

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.KeyEvent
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
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import java.util.Calendar
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Toàn bộ vòng đời của app, tương đương main.py cũ:
 *   scheduler  : hỏi quyền -> lấy lịch -> chọn lịch -> chuẩn bị nội dung -> đưa cho runner
 *   runner     : phát lần lượt các item của playlist rồi lặp lại từ đầu
 *   heartbeat  : mỗi 60s báo server "còn sống + đang phát gì"
 *   internet   : hiện biểu tượng mất kết nối
 *   update     : 5 phút hỏi server có APK mới không; có thì hiện nút "Cập nhật", bấm OK là tải + cài
 * Mọi biến trạng thái chỉ được đụng từ luồng chính (lifecycleScope); mạng chạy trong Dispatchers.IO.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var storage: Storage
    private lateinit var net: Net
    private lateinit var api: SupabaseApi
    private lateinit var resolver: Resolver
    private lateinit var updater: Updater

    private lateinit var playerView: PlayerView
    private lateinit var imageView: ImageView
    private lateinit var webView: WebView
    private lateinit var messageBox: View
    private lateinit var messageProgress: ProgressBar
    private lateinit var messageTitle: TextView
    private lateinit var messageSub: TextView
    private lateinit var offlineBadge: TextView
    private lateinit var updateBanner: TextView

    private var player: ExoPlayer? = null


    // ---- trạng thái
    private var active: Active? = null
    private var runnerJob: Job? = null
    private var showingMedia = false
    private var playbackState = "idle"            // idle | loading | playing | error
    private var currentMediaId: Long? = null
    private var currentScheduleId: Long? = null
    private var ip: String? = null

    // ---- cập nhật app (OTA)
    private enum class UpdateState { NONE, AVAILABLE, DOWNLOADING, INSTALLING, FAILED }
    private var updateState = UpdateState.NONE
    private var pendingOta: Ota? = null
    private val autoTried = HashSet<Long>()           // bản "bắt buộc" chỉ tự tải 1 lần mỗi lần mở app

    // ---- báo cáo
    private val heartbeatNow = Channel<Unit>(Channel.CONFLATED)   // đánh thức heartbeat ngay khi lịch đổi
    @Volatile private var pendingError: String? = null            // gửi lên device_status.last_error 1 lần

    @Volatile private var ytSignal: ((String) -> Unit)? = null   // youtube báo "ended" | "error"
    @Volatile private var ytId: String? = null

    private fun log(msg: String) = Log.i("SIGNAGE", msg)

    // =====================================================================================
    // Khởi tạo
    // =====================================================================================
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
        updateBanner = findViewById(R.id.updateBanner)
        updateBanner.setOnClickListener { startUpdate() }      // cảm ứng / chuột; remote dùng nút OK
        setupWebView()

        val app = application as? SignageApp
        val client = app?.sharedClient ?: OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build()
        storage = app?.storage ?: Storage(applicationContext, client)
        net = Net(client)
        api = SupabaseApi(client, storage)
        resolver = Resolver(storage, net)
        updater = Updater(applicationContext, client)
        KeepAliveService.start(this)
        InstallResultReceiver.listener = { ok, msg ->
            runOnUiThread {
                if (ok) setUpdateState(UpdateState.INSTALLING, "✔ Đã cài xong, ứng dụng đang khởi động lại…")
                else failUpdate(msg)
            }
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { /* chặn nút Back: app quảng cáo không được thoát */ }
        })

        log("Mã thiết bị: ${storage.deviceId}")
        showConnecting()
        lifecycleScope.launch { internetLoop() }
        lifecycleScope.launch { heartbeatLoop() }
        lifecycleScope.launch { scheduler() }
        lifecycleScope.launch { updateLoop() }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    /** Remote TV: nhấn OK / Enter khi đang có nút cập nhật thì bắt đầu cập nhật. */
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        val isOk = keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER ||
            keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
        if (isOk && (updateState == UpdateState.AVAILABLE || updateState == UpdateState.FAILED)) {
            startUpdate()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onDestroy() {
        InstallResultReceiver.listener = null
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

    // =====================================================================================
    // Màn hình
    // =====================================================================================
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

    /** Không còn phát gì (chờ duyệt / bị khóa / không có lịch). */
    private fun resetPlayback() {
        if (showingMedia || currentScheduleId != null) heartbeatNow.trySend(Unit)   // báo ngay: TV không còn dùng lịch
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
        showMessage(
            "Thiết bị chưa được cấp quyền.\nVui lòng liên hệ quản trị viên để kích hoạt.",
            "Mã thiết bị: ${storage.deviceId}", false,
        )
    }

    private fun showIdle(msg: String) { resetPlayback(); showMessage(msg, "Mã thiết bị: ${storage.deviceId}", false) }

    /** Không có gì để phát và không lấy được: chờ có mạng. KHÔNG reset playlist. */
    private fun showWaiting(msg: String?) = showMessage(
        "Chưa có nội dung. Vui lòng kết nối Internet.\nỨng dụng sẽ tự thử lại.",
        if (msg != null) "Chi tiết lỗi: $msg" else "", false,
    )

    // =====================================================================================
    // Vòng PHÁT: chạy lần lượt các item của playlist, hết thì lặp lại từ đầu
    // =====================================================================================
    private suspend fun runner(act: Active) {
        while (true) {
            if (act.items.none { it.ready }) { delay(500); continue }      // chưa tải xong gì: chờ
            val t0 = SystemClock.elapsedRealtime()
            val single = act.items.size == 1          // chỉ lặp trong player khi playlist TRÊN SERVER chỉ có 1 item
            for (item in act.items) {
                if (!item.ready) continue             // item chưa tải xong thì bỏ qua lượt này, lượt sau có thể đã sẵn sàng
                try {
                    playItem(item, single||item.forever)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    log("Lỗi khi phát ${item.title}: $e")
                    delay(1000)
                }
            }
            if (SystemClock.elapsedRealtime() - t0 < 1000) delay(1000)      // chống quay vòng quá nhanh khi mọi item lỗi
        }
    }

    private suspend fun playItem(item: Item, single: Boolean) {
        log("Phát [${item.position}] ${item.mediaType}: ${item.title.ifEmpty { item.url }}")
        currentMediaId = item.mediaId
        if (!showingMedia) { showingMedia = true; heartbeatNow.trySend(Unit) }   // bắt đầu phát: báo ngay lịch đang dùng
        when (item.mediaType) {
            "video" -> playVideo(item, single)
            "image" -> playImage(item, single)
            "youtube" -> playYoutube(item, single)
        }
    }

    private fun limitMs(item: Item): Long {
        val sec = when (item.mediaType) {
            "video" -> item.durationSec ?: Config.MAX_WAIT_SEC
            "youtube" -> item.durationSec ?: Config.MAX_WAIT_SEC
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

    // ---------------------------------------------------------------- VIDEO (ExoPlayer)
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
                    log("Video lỗi: ${error.errorCodeName} - ${error.message}")
                    pendingError = "Video lỗi: ${error.errorCodeName}"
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
                if (result == "ended") return                              // hết video -> item kế
                if (result == null) { log("Hết thời gian chờ, qua item kế"); return }
            } finally {
                p.removeListener(listener)
                p.stop()                                                   // rời item: dừng hẳn, không để chạy ngầm
            }

            // ---- tới đây là lỗi
            attempts++
            if (item.stream) {
                waitForNetwork()                                           // stream chết do mất mạng: chờ có mạng rồi nạp lại
            } else {
                log("File local hỏng, xóa để tải lại")
                item.ready = false; path?.delete()
                return
            }
            if (attempts >= Config.MAX_RETRIES_BEFORE_SKIP) {
                if (!single) { log("Lỗi liên tiếp, bỏ qua item này"); return }
                attempts = 0
            }
            delay(Config.STREAM_RETRY_WAIT_MS)
        }
    }

    // ---------------------------------------------------------------- ẢNH
    private suspend fun playImage(item: Item, single: Boolean) {
        val f = item.path
        val bmp = if (f != null && f.exists()) withContext(Dispatchers.IO) { decodeScaled(f) } else null
        if (bmp == null) { log("Không đọc được ảnh, đánh dấu tải lại"); item.ready = false; f?.delete(); return }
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

    // ---------------------------------------------------------------- YOUTUBE (WebView + trang trung gian)
    private suspend fun playYoutube(item: Item, single: Boolean) {
        val id = youtubeId(item.url)
        if (id == null) { log("URL YouTube không hợp lệ: ${item.url}"); return }

        try {
            while (true) {
                val done = CompletableDeferred<String>()
                ytId = id
                ytSignal = { tag -> done.complete(tag) }
                playbackState = "loading"
                showView(webView)
                webView.loadUrl("${Config.YT_PAGE}?v=$id" + if (single || item.durationSec != null) "&loop=1" else "")

                val result = if (single) done.await() else withTimeoutOrNull(limitMs(item)) { done.await() }
                ytSignal = null

                if (!single) {
                    log("YouTube xong: ${result ?: "hết giờ"}")
                    return                          // hết / lỗi / hết giờ đều qua item kế, KHÔNG nạp lại mãi
                }
                if (result == "error") {
                    waitForNetwork()
                    delay(Config.STREAM_RETRY_WAIT_MS)  // chỉ có mỗi nó: thử lại sau một lúc
                }
            }
        } finally {
            ytSignal = null
            webView.loadUrl("about:blank")          // rời item: tắt trang, không để YouTube chạy ngầm
        }
    }

    private fun youtubeId(url: String): String? =
        Regex("""(?:youtu\.be/|youtube\.com/(?:watch\?(?:.*&)?v=|embed/|shorts/|live/))([A-Za-z0-9_-]{11})""")
            .find(url)?.groupValues?.get(1)

    inner class YtBridge {
        @JavascriptInterface
        fun signal(tag: String) { ytSignal?.invoke(tag) }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        webView.setBackgroundColor(0xFF000000.toInt())
        webView.isFocusable = false
        webView.setOnTouchListener { _, _ -> true }             // không cho chạm / rê vào giao diện YouTube
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false            // cho tự phát (video đã mute)
        }
        webView.addJavascriptInterface(YtBridge(), "Android")
        webView.webViewClient = object : WebViewClient() {
            // trang index.html đổi #hash: "#ended-..." = hết video, "#error-..." = lỗi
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
                    log("WebView lỗi tải trang: ${error?.description}")
                    ytSignal?.invoke("error")
                }
            }
        }
    }

    // =====================================================================================
    // Vòng nền: internet / heartbeat
    // =====================================================================================
    private suspend fun internetLoop() {
        var fails = 0
        while (true) {
            val ok = withContext(Dispatchers.IO) { net.ping() }
            fails = if (ok) 0 else fails + 1
            offlineBadge.visibility = if (fails >= 2) View.VISIBLE else View.GONE
            delay(Config.INTERNET_CHECK_INTERVAL_MS)
        }
    }

    /**
     * Mỗi 60s (hoặc ngay khi lịch đổi) báo server: TV còn sống + đang phát gì + lịch nào.
     * Server dựa vào đây để bật schedule.is_active = true khi có ÍT NHẤT MỘT TV online đang dùng lịch đó.
     */
    private suspend fun heartbeatLoop() {
        while (true) {
            try {
                if (ip == null) ip = withContext(Dispatchers.IO) { net.getIp() }
                val media = if (showingMedia) currentMediaId else null
                val sched = if (showingMedia) currentScheduleId else null
                val state = playbackState
                val err = pendingError ?: ErrorReporter.current()
                withContext(Dispatchers.IO) {
                    api.heartbeat(storage.deviceId, ip, media, sched, state, updater.versionLabel, err)
                }
                if (pendingError == err) pendingError = null      // gửi được rồi mới xóa
                if (ErrorReporter.current() == err) ErrorReporter.clearIfHealthy()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("Heartbeat lỗi: $e")
            }
            withTimeoutOrNull(Config.HEARTBEAT_INTERVAL_MS) { heartbeatNow.receive() }   // hết giờ HOẶC bị đánh thức
        }
    }

    // =====================================================================================
    // Cập nhật app từ xa (OTA)
    // =====================================================================================
    private fun setUpdateState(s: UpdateState, text: String? = null) {
        updateState = s
        if (s == UpdateState.NONE) { updateBanner.visibility = View.GONE; return }
        updateBanner.text = text ?: ""
        updateBanner.visibility = View.VISIBLE
    }

    private fun failUpdate(msg: String) {
        log("Cập nhật lỗi: $msg")
        pendingError = "OTA: $msg"
        setUpdateState(UpdateState.FAILED, "⚠ Cập nhật lỗi: $msg\nNhấn OK để thử lại")
    }

    private fun availableText(o: Ota) = "⬆ Có bản cập nhật ${o.versionName}\nNhấn OK để cập nhật"

    private fun shouldAutoUpdate(ota: Ota): Boolean {
        if (ota.mandatory) return true
        val hour = ServerClock.orgCalendar().get(Calendar.HOUR_OF_DAY)
        return hour in 1..5 // 1h00 - 5h59 sáng: tự động cập nhật đêm không ngắt quãng ban ngày
    }

    /** Định kỳ hỏi server. Có bản mới hơn bản đang chạy thì hiện nút; KHÔNG tự cài (trừ bản mandatory hoặc khung giờ đêm thì tự tải). */
    private suspend fun updateLoop() {
        withContext(Dispatchers.IO) { updater.cleanup() }
        delay(5_000)                                              // để app lên hình trước
        while (true) {
            if (updateState == UpdateState.NONE || updateState == UpdateState.AVAILABLE) {
                try {
                    val ota = withContext(Dispatchers.IO) { api.getLatestOta(storage.deviceId) }
                    if (ota != null && updater.isNewer(ota)) {
                        pendingOta = ota
                        setUpdateState(UpdateState.AVAILABLE, availableText(ota))
                        if (shouldAutoUpdate(ota) && autoTried.add(ota.versionCode)) startUpdate()
                    } else {
                        pendingOta = null
                        setUpdateState(UpdateState.NONE)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    log("Kiểm tra bản cập nhật lỗi: $e")
                }
            }
            delay(Config.UPDATE_CHECK_INTERVAL_MS)
        }
    }

    /** Tải -> kiểm tra -> cài. Người dùng chỉ cần nhấn nút này (và "Cài đặt" trên hộp thoại hệ thống). */
    private fun startUpdate() {
        val ota = pendingOta ?: return
        if (updateState == UpdateState.DOWNLOADING || updateState == UpdateState.INSTALLING) return

        // Android 8+: app phải được bật "Cài ứng dụng không rõ nguồn gốc" (chỉ làm một lần trên mỗi máy).
        if (Build.VERSION.SDK_INT >= 26 && !packageManager.canRequestPackageInstalls()) {
            setUpdateState(UpdateState.FAILED,
                "⚠ Cần cấp quyền cài đặt: bật \"Cho phép từ nguồn này\" cho ứng dụng,\nrồi quay lại và nhấn OK để cập nhật")
            try {
                startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (e: Exception) { log("Không mở được màn hình cấp quyền: $e") }
            return
        }

        setUpdateState(UpdateState.DOWNLOADING, "⬇ Đang tải bản ${ota.versionName}… 0%")
        lifecycleScope.launch {
            try {
                val apk = withContext(Dispatchers.IO) {
                    updater.download(ota) { pct ->
                        runOnUiThread {
                            if (updateState == UpdateState.DOWNLOADING)
                                updateBanner.text = "⬇ Đang tải bản ${ota.versionName}… $pct%"
                        }
                    }
                }
                setUpdateState(UpdateState.INSTALLING, "Đang cài đặt…\nNếu máy hỏi, hãy chọn Cài đặt / Install")
                withContext(Dispatchers.IO) { updater.install(apk) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failUpdate(e.message ?: e.javaClass.simpleName)
            }
        }
    }

    // =====================================================================================
    // Cổng duyệt
    // =====================================================================================
    private var registered = false

    /** "allow" | "denied" (server nói chưa duyệt) | "waiting" (không hỏi được và chưa từng được duyệt). */
    private suspend fun checkAccess(): String {
        var status = withContext(Dispatchers.IO) { api.getStatus(storage.deviceId) }

        if (status == "approved") { storage.setApproved(true); return "allow" }

        if (status == "missing") {                  // server chưa biết TV này -> tự xin phép
            if (!registered) {
                try {
                    withContext(Dispatchers.IO) { api.registerDevice(storage.deviceId) }
                    registered = true
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    log("register_device lỗi: $e")
                }
            }
            status = "pending"
        }
        if (status == "pending") { storage.setApproved(false); return "denied" }

        return if (storage.isApproved()) "allow" else "waiting"
    }

    // =====================================================================================
    // Scheduler: định kỳ lấy lịch, chọn lịch, chuẩn bị nội dung, đưa cho runner
    //  - Lấy lịch lỗi (mất mạng)  -> dùng bản lịch lưu lần cuối, nội dung đã tải vẫn phát được
    //  - Playlist không đổi       -> không đụng tới người đang xem (không giật hình)
    // =====================================================================================
    /** Đổi lịch đang dùng; nếu TV đang phát thì báo server ngay (không chờ 60s) để is_active cập nhật kịp. */
    private fun setSchedule(id: Long?) {
        if (currentScheduleId == id) return
        currentScheduleId = id
        if (showingMedia) heartbeatNow.trySend(Unit)
    }

    private fun startActive(a: Active, scheduleId: Long) {
        runnerJob?.cancel()
        active = a
        setSchedule(scheduleId)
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
                    log("Không lấy được lịch: $lastError")
                    val cached = storage.loadScheduleCache()?.let { runCatching { Schedules.parse(it) }.getOrNull() }
                    schedules = cached ?: throw e            // chưa có bản lưu thì đành báo lỗi
                }

                if (schedules.isEmpty()) {
                    if (fromServer) showIdle("Nhóm thiết bị này chưa có lịch phát.")
                } else {
                    val sched = ScheduleLogic.pick(schedules)
                    if (sched == null) {
                        if (fromServer || active != null) showIdle("Hiện không có lịch phát vào khung giờ này.")
                    } else {
                        val new = Active(sched.scheduleId, sched.playlistId, sched.items)
                        val cur = active
                        if (cur != null && cur.signature == new.signature) {
                            setSchedule(sched.scheduleId)                 // cùng nội dung: không đụng player
                            resolver.resolveAll(cur.items)                // chỉ thử lại phần tử tải hỏng
                        } else if (cur == null) {
                            showConnecting()                              // chưa phát gì: vòng xoay
                            startActive(new, sched.scheduleId)            // runner bắt đầu ngay khi có item đầu sẵn sàng
                            resolver.resolveAll(new.items)
                        } else {
                            resolver.resolveAll(new.items)                // nội dung cũ vẫn phát trong lúc tải
                            startActive(new, sched.scheduleId)
                        }
                        storage.cleanup(resolver.allMediaPaths(schedules))
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = "${e.javaClass.simpleName}: ${e.message}"
                log("Không thể cập nhật: $lastError")
            }

            val a = active
            if (!showingMedia && (a == null || a.items.none { it.ready })) {
                if (lastError != null || a != null) showWaiting(lastError ?: "Chưa tải được nội dung")
            }

            delay(Config.CHECK_INTERVAL_MS)
        }
    }
}
