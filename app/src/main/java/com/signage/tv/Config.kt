package com.signage.tv

/** Cấu hình trung tâm cho SignageTV v2.0.0. */
object Config {
    const val APP_VERSION = BuildConfig.VERSION_NAME
    const val APP_VERSION_CODE = BuildConfig.VERSION_CODE

    const val CHECK_INTERVAL_MS = 30_000L           // hỏi lịch / nội dung mới
    const val POLL_JITTER_MAX_MS = 5_000L           // lệch nhịp hỏi lịch giữa các TV
    const val GATE_CHECK_INTERVAL_MS = 10_000L      // hỏi lại quyền khi chưa được duyệt
    const val HEARTBEAT_INTERVAL_MS = 60_000L       // báo "TV còn sống + lỗi gần nhất"
    const val INTERNET_CHECK_INTERVAL_MS = 30_000L  // kiểm tra internet
    const val OTA_CHECK_INTERVAL_MS = 1_800_000L    // kiểm tra bản cập nhật APK mỗi 30 phút

    const val STREAM_RETRY_WAIT_MS = 15_000L        // chờ giữa các lần thử lại khi lỗi
    const val MAX_RETRIES_BEFORE_SKIP = 3           // lỗi liên tiếp bao nhiêu lần thì bỏ qua item

    // Chia tải mạng (50 TV cùng tải lúc đổi lịch hoặc OTA)
    const val DOWNLOAD_JITTER_MAX_MS = 45_000L      // chờ ngẫu nhiên tối đa 45s khi cập nhật ngầm
    const val COLD_START_JITTER_MAX_MS = 2_500L     // khởi động nguội: tải nhanh tối đa 2.5s

    const val STREAM_THRESHOLD_MB = 50.0            // video >= số MB này thì stream từ URL
    const val DEFAULT_IMAGE_SEC = 10.0              // ảnh không ghi thời gian
    const val MAX_WAIT_SEC = 1800.0                 // mốc dự phòng video/youtube không ghi thời gian

    const val DEFAULT_TIMEZONE = "Asia/Ho_Chi_Minh"
    const val DEFAULT_DISPLAY_MODE = "fit"          // "fit" (giữ tỉ lệ, viền đen) | "zoom" (cắt lấp đầy)

    const val MUTED = true

    /** Trang trung gian phát YouTube (file web/index.html đã host). */
    const val YT_PAGE = "https://hoangda24312.github.io/Digital-Signae/"

    val SUPABASE_URL: String = BuildConfig.SUPABASE_URL.trimEnd('/')
    val SUPABASE_KEY: String = BuildConfig.SUPABASE_KEY
}
