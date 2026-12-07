package com.signage.tv

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.random.Random

/**
 * Chuẩn bị từng item: có file thì dùng, video lớn thì stream, còn lại tải về.
 * Có cơ chế chia tải (jitter) khi nhiều TV cùng nhận lịch mới một lúc.
 */
class Resolver(private val storage: Storage, private val net: Net) {
    private val mbCache = HashMap<String, Double>()

    suspend fun resolveAll(items: List<Item>, isColdStart: Boolean) {
        var appliedBatchJitter = false
        for (item in items) {
            if (item.ready) continue
            val needsDownload = (item.mediaType == "video" || item.mediaType == "image") &&
                !storage.mediaPathFor(item.url, item.mediaType).let { it.exists() && it.length() > 0 }

            if (needsDownload && !appliedBatchJitter) {
                val jitterMs = computeJitterMs(storage.deviceId, isColdStart)
                if (jitterMs > 0) {
                    Log.i("SIGNAGE", "Chia tải mạng: chờ ${jitterMs}ms trước khi tải nội dung mới")
                    delay(jitterMs)
                }
                appliedBatchJitter = true
            }
            resolve(item)
        }
    }

    private suspend fun resolve(item: Item) = withContext(Dispatchers.IO) {
        if (item.ready) return@withContext
        if (item.mediaType == "youtube") {
            item.ready = true
            return@withContext
        }
        if (item.mediaType != "video" && item.mediaType != "image") return@withContext

        val dest = storage.mediaPathFor(item.url, item.mediaType)
        item.path = dest
        if (dest.exists() && dest.length() > 0) {
            item.ready = true
            return@withContext
        }

        if (item.mediaType == "video") {
            var mb: Double? = mbCache[item.url] ?: item.sizeBytes?.let { it / (1024.0 * 1024.0) }
            if (mb == null) mb = net.checkMb(item.url)
            if (mb != null) mbCache[item.url] = mb
            if (mb != null && mb >= Config.STREAM_THRESHOLD_MB) {
                item.stream = true
                item.ready = true
                return@withContext
            }
        }
        item.ready = storage.download(item.url, dest)
    }

    /**
     * Kết hợp hash ổn định của deviceId + nhiễu ngẫu nhiên để phân tán đều 50 TV
     * trong khoảng 0..45s (khi đổi lịch ngầm) hoặc 0..2.5s (khi màn hình đang trống).
     */
    private fun computeJitterMs(deviceId: String, isColdStart: Boolean): Long {
        val maxMs = if (isColdStart) Config.COLD_START_JITTER_MAX_MS else Config.DOWNLOAD_JITTER_MAX_MS
        if (maxMs <= 0L) return 0L
        val hashUnit = ((deviceId.hashCode().toLong() and 0x7FFFFFFFL) % 1000L) / 1000.0
        val jitterUnit = (hashUnit * 0.7) + (Random.nextDouble() * 0.3)
        return (jitterUnit * maxMs).toLong().coerceIn(0L, maxMs)
    }

    fun allMediaPaths(schedules: List<Schedule>): Set<java.io.File> {
        val keep = HashSet<java.io.File>()
        for (s in schedules) for (i in s.items) {
            if (i.mediaType == "video" || i.mediaType == "image") {
                keep.add(storage.mediaPathFor(i.url, i.mediaType))
            }
        }
        return keep
    }
}
