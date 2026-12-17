package de.svenzedder.pdfbetrachter

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import java.io.FileOutputStream
import java.util.concurrent.ExecutorService

/**
 * Druckt das Dokument so, wie es angezeigt wird (inklusive der Drehungen je Seite).
 * Die Seiten werden als Bild mit 150 dpi neu aufgebaut – so lassen sich auch
 * passwortgeschützte PDFs drucken.
 */
class DruckAdapter(
    private val context: Context,
    private val name: String,
    private val seitenzahl: Int,
    private val drehungen: Map<Int, Int>,
    private val hintergrund: ExecutorService,
    private val seitenGroesse: (Int) -> Pair<Int, Int>,
    private val rendern: (nr: Int, grad: Int, breitePixel: Int) -> Bitmap
) : PrintDocumentAdapter() {

    private val haupt = Handler(Looper.getMainLooper())

    override fun onLayout(
        alt: PrintAttributes?, neu: PrintAttributes, abbruch: CancellationSignal,
        callback: LayoutResultCallback, extras: Bundle?
    ) {
        if (abbruch.isCanceled) { callback.onLayoutCancelled(); return }
        val info = PrintDocumentInfo.Builder("$name.pdf")
            .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
            .setPageCount(seitenzahl)
            .build()
        callback.onLayoutFinished(info, alt != neu)
    }

    override fun onWrite(
        bereiche: Array<out PageRange>, ziel: ParcelFileDescriptor,
        abbruch: CancellationSignal, callback: WriteResultCallback
    ) {
        hintergrund.execute {
            val ausgabe = PdfDocument()
            try {
                val malen = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
                for (nr in 0 until seitenzahl) {
                    if (abbruch.isCanceled) {
                        haupt.post { callback.onWriteCancelled() }
                        return@execute
                    }
                    if (bereiche.none { it == PageRange.ALL_PAGES || nr in it.start..it.end }) continue
                    val grad = drehungen[nr] ?: 0
                    val (pw, ph) = seitenGroesse(nr)
                    val quer = grad == 90 || grad == 270
                    val breitePt = if (quer) ph else pw
                    val hoehePt = if (quer) pw else ph
                    val bild = rendern(nr, grad, breitePt * DPI / 72)
                    val seite = ausgabe.startPage(PdfDocument.PageInfo.Builder(breitePt, hoehePt, nr + 1).create())
                    seite.canvas.drawBitmap(bild, null, RectF(0f, 0f, breitePt.toFloat(), hoehePt.toFloat()), malen)
                    ausgabe.finishPage(seite)
                    bild.recycle()
                }
                FileOutputStream(ziel.fileDescriptor).use { ausgabe.writeTo(it) }
                haupt.post { callback.onWriteFinished(arrayOf(PageRange.ALL_PAGES)) }
            } catch (e: Exception) {
                haupt.post { callback.onWriteFailed(context.getString(R.string.druck_fehler)) }
            } finally {
                ausgabe.close()
            }
        }
    }

    companion object {
        private const val DPI = 150
    }
}
