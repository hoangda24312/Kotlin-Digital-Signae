package com.signage.tv

/** Cấu hình. Chỉ sửa số liệu ở đây (tương đương config.py cũ). */
object Config {
    const val DEFAULT_TIMEZONE = "Asia/Ho_Chi_Minh" // Múi giờ mặc định
    const val CHECK_INTERVAL_MS = 30_000L           // hỏi lịch / nội dung mới
    const val GATE_CHECK_INTERVAL_MS = 10_000L      // hỏi lại quyền khi chưa được duyệt
    const val HEARTBEAT_INTERVAL_MS = 60_000L       // báo "TV còn sống"
    const val INTERNET_CHECK_INTERVAL_MS = 30_000L  // kiểm tra internet
    const val UPDATE_CHECK_INTERVAL_MS = 86_400_000L   // hỏi server có bản APK mới không (1 ngày / 24 giờ)
    const val STREAM_RETRY_WAIT_MS = 15_000L        // chờ giữa các lần thử lại khi lỗi
    const val MAX_RETRIES_BEFORE_SKIP = 3           // lỗi liên tiếp bao nhiêu lần thì bỏ qua item (playlist nhiều item)

    const val STREAM_THRESHOLD_MB = 50.0   // video >= số MB này thì stream từ URL, không tải
    const val DEFAULT_IMAGE_SEC = 10.0     // ảnh không ghi thời gian
    const val MAX_WAIT_SEC = 1800.0        // video/youtube không ghi thời gian: mốc dự phòng

    const val MUTED = true                 // quảng cáo: tắt tiếng

    /** Trang trung gian phát YouTube (file web/index.html đã host). */
    const val YT_PAGE = "https://hoangda24312.github.io/Kotlin-Digital-Signae/web/"

    val SUPABASE_URL: String = BuildConfig.SUPABASE_URL.trimEnd('/')
    val SUPABASE_KEY: String = BuildConfig.SUPABASE_KEY
}
