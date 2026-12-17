package de.svenzedder.pdfbetrachter

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.OverScroller
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Zeigt ein Seitenbild mit Zoom (Zwei-Finger-Geste) und Verschieben.
 * 100 % bedeutet: Die Seite füllt die Breite der Ansicht.
 */
class ZoomAnsicht @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    /** Wird aufgerufen, wenn sich der Zoom durch die Geste ändert (Endwert nach dem Loslassen). */
    var beiZoomAenderung: ((Int) -> Unit)? = null
    /** Wischen über den Rand hinaus: -1 = vorherige Seite, +1 = nächste Seite. */
    var beiSeitenWischen: ((Int) -> Unit)? = null

    private var bild: Bitmap? = null
    private val malen = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val ziel = RectF()

    /** Zoom in Prozent. */
    var zoom = 100f
        private set
    private var versatzX = 0f
    private var versatzY = 0f
    private val scroller = OverScroller(context)
    private var gesteAktiv = false

    private val skalierung = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
            gesteAktiv = true
            scroller.forceFinished(true)
            return true
        }

        override fun onScale(detector: ScaleGestureDetector): Boolean {
            zoomUm(zoom * detector.scaleFactor, detector.focusX, detector.focusY)
            return true
        }

        override fun onScaleEnd(detector: ScaleGestureDetector) {
            beiZoomAenderung?.invoke(zoom.roundToInt())
        }
    })

    private val gesten = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean {
            scroller.forceFinished(true)
            gesteAktiv = false
            return true
        }

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            if (skalierung.isInProgress) return false
            versatzX -= dx
            versatzY -= dy
            begrenzen()
            invalidate()
            return true
        }

        override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
            if (gesteAktiv || bild == null) return false
            val start = e1 ?: return false
            val dx = e2.x - start.x
            val dy = e2.y - start.y
            // Seitenwechsel, wenn waagerecht gewischt wird und die Seite schon am Rand steht.
            if (abs(dx) > abs(dy) * 1.5f && abs(dx) > 100 && abs(vx) > 600) {
                val (minX, maxX) = grenzenX()
                if (dx < 0 && versatzX <= minX + 1f) { beiSeitenWischen?.invoke(1); return true }
                if (dx > 0 && versatzX >= maxX - 1f) { beiSeitenWischen?.invoke(-1); return true }
            }
            val (minX, maxX) = grenzenX()
            val (minY, maxY) = grenzenY()
            scroller.fling(
                versatzX.roundToInt(), versatzY.roundToInt(), vx.roundToInt(), vy.roundToInt(),
                minX.roundToInt(), maxX.roundToInt(), minY.roundToInt(), maxY.roundToInt()
            )
            postInvalidateOnAnimation()
            return true
        }
    })

    fun setzeBild(neu: Bitmap?, nachOben: Boolean) {
        val alt = bild
        bild = neu
        if (nachOben) {
            versatzY = 0f
            versatzX = (width - inhaltBreite()) / 2f
        }
        begrenzen()
        invalidate()
        if (alt != null && alt !== neu) alt.recycle()
    }

    val hatBild: Boolean get() = bild != null

    /** Startwert vor dem ersten Anzeigen (z. B. zuletzt gespeicherter Zoom). */
    fun setzeStartZoom(prozent: Float) {
        zoom = prozent.coerceIn(MIN_ZOOM, MAX_ZOOM)
    }

    /** Setzt den Zoom (z. B. über die Knöpfe), Mittelpunkt bleibt erhalten. */
    fun setzeZoom(prozent: Float) {
        zoomUm(prozent, width / 2f, height / 2f)
    }

    private fun zoomUm(prozent: Float, fx: Float, fy: Float) {
        val neu = prozent.coerceIn(MIN_ZOOM, MAX_ZOOM)
        val f = neu / zoom
        versatzX = fx - (fx - versatzX) * f
        versatzY = fy - (fy - versatzY) * f
        zoom = neu
        begrenzen()
        invalidate()
    }

    private fun inhaltBreite(): Float = width * zoom / 100f

    private fun inhaltHoehe(): Float {
        val b = bild ?: return 0f
        return inhaltBreite() * b.height / b.width
    }

    private fun grenzenX(): Pair<Float, Float> {
        val w = inhaltBreite()
        return if (w <= width) ((width - w) / 2f).let { it to it } else (width - w) to 0f
    }

    private fun grenzenY(): Pair<Float, Float> {
        val h = inhaltHoehe()
        return if (h <= height) ((height - h) / 2f).let { it to it } else (height - h) to 0f
    }

    private fun begrenzen() {
        val (minX, maxX) = grenzenX()
        val (minY, maxY) = grenzenY()
        versatzX = versatzX.coerceIn(minX, maxX)
        versatzY = versatzY.coerceIn(minY, maxY)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        begrenzen()
    }

    override fun onDraw(canvas: Canvas) {
        if (scroller.computeScrollOffset()) {
            versatzX = scroller.currX.toFloat()
            versatzY = scroller.currY.toFloat()
            postInvalidateOnAnimation()
        }
        val b = bild ?: return
        if (b.isRecycled) return
        ziel.set(versatzX, versatzY, versatzX + inhaltBreite(), versatzY + inhaltHoehe())
        canvas.drawBitmap(b, null, ziel, malen)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        skalierung.onTouchEvent(event)
        gesten.onTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP) performClick()
        return true
    }

    override fun performClick(): Boolean = super.performClick()

    companion object {
        const val MIN_ZOOM = 10f
        const val MAX_ZOOM = 800f
    }
}
