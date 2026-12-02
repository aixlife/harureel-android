package ai.aixlife.harureel

import android.content.Context
import android.graphics.Bitmap
import android.util.Size
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.label.ImageLabeling
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlin.coroutines.resume

private class Stat(val photo: Photo, val sharp: Double, val hash: Long)

const val CUT_SEC = 2.0

/**
 * selected: 시간순 사진 id. reasons: 우리가 실제 계산한 신호로만 만든 이유 한 줄.
 * groups: 선택된 사진 → 같은 유사 묶음 후보 id(자기 포함, 2장 이상일 때만).
 * suggestion: 온디바이스 이미지 라벨로 만든 제목 제안(매핑 없으면 null).
 */
data class Analysis(
    val selected: List<Long>,
    val reasons: Map<Long, String>,
    val groups: Map<Long, List<Long>>,
    val suggestion: String?,
)

/** 베스트 컷: 흐림 제외 -> 연속 유사 하나만 -> 시간순 고르게 분산. */
suspend fun analyze(ctx: Context, photos: List<Photo>, count: Int): Analysis {
    val sem = Semaphore(8)
    val stats: List<Stat> = coroutineScope {
        photos.map { p ->
            async(Dispatchers.IO) {
                sem.withPermit {
                    runCatching {
                        val bmp = ctx.contentResolver.loadThumbnail(p.uri, Size(160, 160), null)
                        val s = Stat(p, laplacianVariance(bmp), dHash(bmp))
                        bmp.recycle()
                        s
                    }.getOrNull()
                }
            }
        }.awaitAll().filterNotNull()
    }
    if (stats.isEmpty()) return Analysis(emptyList(), emptyMap(), emptyMap(), null)
    val median = stats.map { it.sharp }.sorted()[stats.size / 2]
    val first = stats.first().photo.id
    val last = stats.last().photo.id

    // 연속 유사 묶음(흐린 사진은 먼저 제외). 묶음의 대표는 가장 선명한 한 장.
    val sharpOnes = stats.filter { it.sharp >= median * 0.5 }
    val runs = ArrayList<MutableList<Stat>>()
    for (s in sharpOnes) {
        val prev = runs.lastOrNull()?.last()
        if (prev != null && java.lang.Long.bitCount(prev.hash xor s.hash) <= 8) runs.last() += s else runs += mutableListOf(s)
    }

    val reasons = HashMap<Long, String>()
    val groups = HashMap<Long, List<Long>>()
    val chosenRuns: List<List<Stat>> = if (runs.size >= count) {
        // 시간순 N 구간으로 나눠 구간마다 묶음 하나
        (0 until count).map { i ->
            val from = i * runs.size / count
            val to = ((i + 1) * runs.size / count).coerceAtLeast(from + 1)
            runs.subList(from, to).maxBy { r -> r.maxOf { it.sharp } }
        }
    } else runs

    val chosen = ArrayList<Stat>()
    for (r in chosenRuns) {
        val top = r.maxBy { it.sharp }
        chosen += top
        reasons[top.photo.id] = when {
            r.size >= 2 -> "비슷한 ${r.size}장 중 가장 선명"
            top.photo.id == first -> "첫 장면"
            top.photo.id == last -> "마지막 장면"
            top.sharp >= median -> "흔들림 적음"
            else -> "시간 순으로 고르게 선택"
        }
        if (r.size >= 2) groups[top.photo.id] = r.map { it.photo.id }
    }
    // 묶음 수가 모자라면(전부 비슷한 사진 등) 제외했던 사진 중 선명한 순으로 채운다
    if (chosen.size < count) {
        val rest = stats.filter { s -> chosen.none { it.photo.id == s.photo.id } }
            .sortedByDescending { it.sharp }.take(count - chosen.size)
        for (s in rest) {
            chosen += s
            reasons[s.photo.id] = if (s.sharp >= median * 0.5) "장수를 채우려고 선택" else "장수를 채우려고 선택(조금 흐림)"
        }
    }
    val ordered = chosen.sortedBy { it.photo.takenMs }
    val suggestion = runCatching { suggestTitle(ctx, ordered.map { it.photo }) }.getOrNull()
    return Analysis(ordered.map { it.photo.id }, reasons, groups, suggestion)
}

// 사업 현장 라벨은 제목 전체를 바로 제안(가중치 2배), 일반 풍경 라벨은 "오늘의 OO"
private val BIZ_TITLE = mapOf(
    "Food" to "오늘의 메뉴", "Drink" to "오늘의 메뉴", "Beverage" to "오늘의 메뉴", "Cuisine" to "오늘의 메뉴",
    "Dish" to "오늘의 메뉴", "Meal" to "오늘의 메뉴", "Cake" to "오늘의 메뉴", "Coffee" to "오늘의 메뉴",
    "Dessert" to "오늘의 메뉴", "Cocktail" to "오늘의 메뉴", "Tableware" to "오늘의 메뉴", "Baked goods" to "오늘의 메뉴",
    "Classroom" to "강의 현장", "Whiteboard" to "강의 현장", "Presentation" to "강의 현장", "Lecture" to "강의 현장",
    "Conference" to "강의 현장", "Audience" to "강의 현장", "Crowd" to "강의 현장", "Team" to "강의 현장", "Meeting" to "강의 현장",
    "Shelf" to "매장 풍경", "Shelving" to "매장 풍경", "Retail" to "매장 풍경", "Shop" to "매장 풍경", "Boutique" to "매장 풍경",
    "Interior design" to "매장 풍경", "Furniture" to "매장 풍경", "Display window" to "매장 풍경",
    "Stage" to "행사 현장", "Concert" to "행사 현장", "Performance" to "행사 현장", "Event" to "행사 현장", "Festival" to "행사 현장",
)
private val NATURE_KO = mapOf(
    "Dog" to "강아지", "Cat" to "고양이", "Bird" to "새", "Flower" to "꽃", "Plant" to "식물", "Tree" to "나무",
    "Sky" to "하늘", "Cloud" to "구름", "Sunset" to "노을", "Beach" to "바다", "Sea" to "바다", "Ocean" to "바다",
    "Mountain" to "산", "Snow" to "눈", "Building" to "건물", "Car" to "드라이브",
)

private suspend fun suggestTitle(ctx: Context, photos: List<Photo>): String? {
    if (photos.isEmpty()) return null
    val sample = (0 until minOf(8, photos.size)).map { photos[it * photos.size / minOf(8, photos.size)] }
    val labeler = ImageLabeling.getClient(ImageLabelerOptions.DEFAULT_OPTIONS)
    val score = HashMap<String, Float>()
    try {
        for (p in sample) {
            val bmp = runCatching { ctx.contentResolver.loadThumbnail(p.uri, Size(320, 320), null) }.getOrNull() ?: continue
            val labels = suspendCancellableCoroutine { c ->
                labeler.process(InputImage.fromBitmap(bmp, 0))
                    .addOnSuccessListener { c.resume(it) }
                    .addOnFailureListener { c.resume(emptyList()) }
            }
            bmp.recycle()
            for (l in labels) {
                if (l.confidence < 0.6f) continue
                val biz = BIZ_TITLE[l.text]
                if (biz != null) { score[biz] = (score[biz] ?: 0f) + 2f * l.confidence; continue }
                val n = NATURE_KO[l.text] ?: continue
                score["오늘의 $n"] = (score["오늘의 $n"] ?: 0f) + l.confidence
            }
        }
    } finally { labeler.close() }
    return score.maxByOrNull { it.value }?.key
}

private fun gray(bmp: Bitmap, w: Int, h: Int): IntArray {
    val s = Bitmap.createScaledBitmap(bmp, w, h, true)
    val px = IntArray(w * h)
    s.getPixels(px, 0, w, 0, 0, w, h)
    if (s !== bmp) s.recycle()
    return IntArray(w * h) { i ->
        val c = px[i]
        (((c shr 16) and 255) * 299 + ((c shr 8) and 255) * 587 + (c and 255) * 114) / 1000
    }
}

private fun laplacianVariance(bmp: Bitmap): Double {
    val w = 128
    val h = (128f * bmp.height / bmp.width).toInt().coerceAtLeast(8)
    val g = gray(bmp, w, h)
    var sum = 0.0
    var sum2 = 0.0
    var n = 0
    for (y in 1 until h - 1) for (x in 1 until w - 1) {
        val v = 4 * g[y * w + x] - g[y * w + x - 1] - g[y * w + x + 1] - g[(y - 1) * w + x] - g[(y + 1) * w + x]
        sum += v; sum2 += v.toDouble() * v; n++
    }
    val mean = sum / n
    return sum2 / n - mean * mean
}

private fun dHash(bmp: Bitmap): Long {
    val g = gray(bmp, 9, 8)
    var hash = 0L
    for (y in 0 until 8) for (x in 0 until 8) {
        hash = hash shl 1
        if (g[y * 9 + x] > g[y * 9 + x + 1]) hash = hash or 1L
    }
    return hash
}
