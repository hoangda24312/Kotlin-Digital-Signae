package com.signage.tv

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Chuẩn bị từng item: có file thì dùng, video lớn thì stream, còn lại tải về. Gán item.ready. */
class Resolver(private val storage: Storage, private val net: Net) {
    private val mbCache = HashMap<String, Double>()    // url -> MB (hỏi một lần)

    suspend fun resolveAll(items: List<Item>) { for (i in items) resolve(i) }

    private suspend fun resolve(item: Item) = withContext(Dispatchers.IO) {
        if (item.ready) return@withContext
        if (item.mediaType == "youtube") { item.ready = true; return@withContext }
        if (item.mediaType != "video" && item.mediaType != "image") return@withContext

        val dest = storage.mediaPathFor(item.url, item.mediaType)
        item.path = dest
        if (dest.exists() && dest.length() > 0) { item.ready = true; return@withContext }   // đã có file: khỏi hỏi mạng

        if (item.mediaType == "video") {
            var mb: Double? = mbCache[item.url] ?: item.sizeBytes?.let { it / (1024.0 * 1024.0) }
            if (mb == null) mb = net.checkMb(item.url)
            if (mb != null) mbCache[item.url] = mb
            if (mb != null && mb >= Config.STREAM_THRESHOLD_MB) {
                item.stream = true       // video lớn: phát thẳng từ URL
                item.ready = true
                return@withContext
            }
        }
        item.ready = storage.download(item.url, dest)
    }

    /** Mọi file nằm trong bất kỳ lịch nào, để không xóa nhầm file của lịch giờ khác. */
    fun allMediaPaths(schedules: List<Schedule>): Set<java.io.File> {
        val keep = HashSet<java.io.File>()
        for (s in schedules) for (i in s.items) {
            if (i.mediaType == "video" || i.mediaType == "image") keep.add(storage.mediaPathFor(i.url, i.mediaType))
        }
        return keep
    }
}
