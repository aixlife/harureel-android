package ai.aixlife.harureel

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import java.util.Calendar

data class Photo(val id: Long, val uri: Uri, val takenMs: Long, val mime: String)

/** collection=true 이면 "이번 주/이번 달" 모음(8장 기준 없음, 3장 이상). id 는 음수. */
data class Album(val id: Long, val name: String, val photos: List<Photo>, val collection: Boolean = false) {
    val cover: Photo get() = photos[photos.size / 2]

    private fun cal(ms: Long) = Calendar.getInstance().apply { timeInMillis = ms }
    private fun ymd(c: Calendar) = "%04d.%02d.%02d".format(c[Calendar.YEAR], c[Calendar.MONTH] + 1, c[Calendar.DAY_OF_MONTH])

    val dateLine: String get() = ymd(cal(photos.first().takenMs))

    /** 기념 카드용 날짜: 하루면 "2025.02.17", 여러 날이면 "2025.11.01 ~ 11.03" */
    val rangeLine: String
        get() {
            val a = cal(photos.first().takenMs)
            val b = cal(photos.last().takenMs)
            if (a[Calendar.YEAR] == b[Calendar.YEAR] && a[Calendar.DAY_OF_YEAR] == b[Calendar.DAY_OF_YEAR]) return ymd(a)
            val tail = if (a[Calendar.YEAR] == b[Calendar.YEAR]) "%02d.%02d".format(b[Calendar.MONTH] + 1, b[Calendar.DAY_OF_MONTH]) else ymd(b)
            return "${ymd(a)} ~ $tail"
        }
}

private const val GAP_MS = 6 * 60 * 60 * 1000L
private const val MIN_PHOTOS = 8
private const val MIN_COLLECTION = 3

/** DCIM/Camera 사진만 시간순으로 읽는다(스크린샷·카톡·Download 는 경로로 제외). */
fun loadCameraPhotos(ctx: Context): List<Photo> {
    val out = ArrayList<Photo>()
    val proj = arrayOf(
        MediaStore.Images.Media._ID,
        MediaStore.Images.Media.DATE_TAKEN,
        MediaStore.Images.Media.DATE_ADDED,
        MediaStore.Images.Media.MIME_TYPE,
    )
    ctx.contentResolver.query(
        MediaStore.Images.Media.EXTERNAL_CONTENT_URI, proj,
        "${MediaStore.Images.Media.RELATIVE_PATH} LIKE ?", arrayOf("DCIM/Camera%"),
        "${MediaStore.Images.Media.DATE_TAKEN} ASC",
    )?.use { c ->
        while (c.moveToNext()) {
            val id = c.getLong(0)
            var t = c.getLong(1)
            if (t <= 0) t = c.getLong(2) * 1000
            val mime = c.getString(3) ?: "image/jpeg"
            if (!mime.startsWith("image/")) continue
            out += Photo(id, ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id), t, mime)
        }
    }
    return out.sortedBy { it.takenMs }
}

fun groupAlbums(photos: List<Photo>): List<Album> {
    val groups = ArrayList<MutableList<Photo>>()
    for (p in photos) {
        val last = groups.lastOrNull()
        if (last != null && p.takenMs - last.last().takenMs <= GAP_MS) last += p else groups += mutableListOf(p)
    }
    return groups.filter { it.size >= MIN_PHOTOS }
        .map { Album(it.first().id, albumName(it.first().takenMs, it.last().takenMs), it) }
        .reversed() // 최신 앨범이 위
}

/** 이번 주(월요일부터)·이번 달(1일부터) 사진이 3장 이상이면 모음 카드. */
fun buildCollections(photos: List<Photo>, nowMs: Long = System.currentTimeMillis()): List<Album> {
    val wk = Calendar.getInstance().apply {
        timeInMillis = nowMs; firstDayOfWeek = Calendar.MONDAY
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        val back = (get(Calendar.DAY_OF_WEEK) - Calendar.MONDAY + 7) % 7
        add(Calendar.DAY_OF_YEAR, -back)
    }.timeInMillis
    val mo = Calendar.getInstance().apply {
        timeInMillis = nowMs; set(Calendar.DAY_OF_MONTH, 1)
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis
    val out = ArrayList<Album>()
    val w = photos.filter { it.takenMs in wk..nowMs }
    if (w.size >= MIN_COLLECTION) out += Album(-1, "이번 주", w, collection = true)
    val m = photos.filter { it.takenMs in mo..nowMs }
    if (m.size >= MIN_COLLECTION) out += Album(-2, "이번 달", m, collection = true)
    return out
}

fun albumName(startMs: Long, endMs: Long): String {
    val a = Calendar.getInstance().apply { timeInMillis = startMs }
    val b = Calendar.getInstance().apply { timeInMillis = endMs }
    val sameDay = a[Calendar.YEAR] == b[Calendar.YEAR] && a[Calendar.DAY_OF_YEAR] == b[Calendar.DAY_OF_YEAR]
    return when {
        sameDay -> "${a[Calendar.YEAR]}년 ${a[Calendar.MONTH] + 1}월 ${a[Calendar.DAY_OF_MONTH]}일"
        a[Calendar.MONTH] == b[Calendar.MONTH] && a[Calendar.YEAR] == b[Calendar.YEAR] ->
            "${a[Calendar.MONTH] + 1}월 ${a[Calendar.DAY_OF_MONTH]}일~${b[Calendar.DAY_OF_MONTH]}일"
        else -> "${a[Calendar.MONTH] + 1}월 ${a[Calendar.DAY_OF_MONTH]}일~${b[Calendar.MONTH] + 1}월 ${b[Calendar.DAY_OF_MONTH]}일"
    }
}
