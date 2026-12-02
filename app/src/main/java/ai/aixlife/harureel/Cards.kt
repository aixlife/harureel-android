package ai.aixlife.harureel

import ai.aixlife.harureel.ui.theme.BrandBlue
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.compose.ui.graphics.toArgb

const val VW = 1080
const val VH = 1920

private fun paint(size: Float, bold: Boolean) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
    color = Color.WHITE
    textSize = size
    typeface = Typeface.create(Typeface.DEFAULT, if (bold) Typeface.BOLD else Typeface.NORMAL)
}

private fun Canvas.centered(text: String, p: TextPaint, cx: Float, top: Float, width: Int): Float {
    val l = StaticLayout.Builder.obtain(text, 0, text.length, p, width)
        .setAlignment(Layout.Alignment.ALIGN_CENTER).setMaxLines(3)
        .setEllipsize(android.text.TextUtils.TruncateAt.END).build()
    save(); translate(cx - width / 2f, top); l.draw(this); restore()
    return l.height.toFloat()
}

/** 첫 2초 상단 제목 자막용: 투명 전체 프레임 + 반투명 검정 판 위의 흰 글자. */
fun titleBitmap(title: String): Bitmap {
    val bmp = Bitmap.createBitmap(VW, VH, Bitmap.Config.ARGB_8888)
    val c = Canvas(bmp)
    val p = paint(64f, true)
    val w = 880
    val l = StaticLayout.Builder.obtain(title, 0, title.length, p, w)
        .setAlignment(Layout.Alignment.ALIGN_CENTER).setMaxLines(2)
        .setEllipsize(android.text.TextUtils.TruncateAt.END).build()
    val top = 230f
    val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(140, 0, 0, 0) }
    c.drawRoundRect(RectF(VW / 2f - w / 2f - 40, top - 28, VW / 2f + w / 2f + 40, top + l.height + 28), 40f, 40f, bg)
    c.save(); c.translate(VW / 2f - w / 2f, top); l.draw(c); c.restore()
    return bmp
}

/** 끝 2초 기념 카드: 제목 / 날짜 / 하루릴. 위치 정보 없음. */
fun endCardBitmap(title: String, date: String): Bitmap {
    val bmp = Bitmap.createBitmap(VW, VH, Bitmap.Config.ARGB_8888)
    val c = Canvas(bmp)
    c.drawColor(BrandBlue.toArgb())
    val h1 = c.centered(title, paint(96f, true), VW / 2f, 760f, 880)
    c.centered(date, paint(52f, false), VW / 2f, 760f + h1 + 40f, 880)
    c.centered("하루릴", paint(56f, true), VW / 2f, 1640f, 880)
    return bmp
}
