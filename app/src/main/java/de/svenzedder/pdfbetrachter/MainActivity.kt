package de.svenzedder.pdfbetrachter

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.print.PrintAttributes
import android.print.PrintManager
import android.provider.OpenableColumns
import android.text.InputType
import android.view.View
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import io.legere.pdfiumandroid.PdfDocument
import io.legere.pdfiumandroid.PdfPasswordException
import io.legere.pdfiumandroid.PdfiumCore
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * PDF-Betrachter: zeigt ein PDF seitenweise an.
 * - Drei Knöpfe oben rechts drehen die aktuell sichtbare Seite (90° rechts, 180°, 90° links).
 * - Zoom per Zwei-Finger-Geste oder über zwei Knöpfe unten links (lange drücken = Wert ändern).
 * - Unten rechts: Drucken (mit den eingestellten Drehungen).
 * - Passwortgeschützte PDFs werden nach Abfrage des Passworts geöffnet.
 * Die Drehung gilt nur für Anzeige und Druck, die Datei selbst wird nicht verändert.
 */
class MainActivity : Activity() {

    private lateinit var pdfium: PdfiumCore
    private val hintergrund: ExecutorService = Executors.newSingleThreadExecutor()
    private val haupt = Handler(Looper.getMainLooper())

    private var dokument: Uri? = null
    private var pdf: PdfDocument? = null
    private var seitenzahl = 0
    private var seite = 0
    /** Drehung je Seite in Grad (0, 90, 180, 270). */
    private val drehungen = HashMap<Int, Int>()
    /** Zählt Darstellungsaufträge; veraltete Ergebnisse werden verworfen. */
    private var auftrag = 0
    private var dargestellteBreite = 0

    private val einstellungen by lazy { getSharedPreferences("einstellungen", MODE_PRIVATE) }

    private lateinit var ansicht: ZoomAnsicht
    private lateinit var hinweis: TextView
    private lateinit var dateiname: TextView
    private lateinit var seitenanzeige: TextView
    private lateinit var seitenbereich: View
    private lateinit var drehKnoepfe: List<View>
    private lateinit var btnZurueck: ImageButton
    private lateinit var btnVor: ImageButton
    private lateinit var btnDrucken: ImageButton
    private lateinit var zoomKnoepfe: List<TextView>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        pdfium = PdfiumCore(this)

        ansicht = findViewById(R.id.seitenbild)
        hinweis = findViewById(R.id.hinweis)
        dateiname = findViewById(R.id.dateiname)
        seitenanzeige = findViewById(R.id.seitenanzeige)
        seitenbereich = findViewById(R.id.seitenbereich)
        btnZurueck = findViewById(R.id.btnZurueck)
        btnVor = findViewById(R.id.btnVor)
        btnDrucken = findViewById(R.id.btnDrucken)
        drehKnoepfe = listOf(findViewById(R.id.btnRechts), findViewById(R.id.btn180), findViewById(R.id.btnLinks))
        zoomKnoepfe = listOf(findViewById(R.id.btnZoom1), findViewById(R.id.btnZoom2))

        randAbstaendeSetzen()

        findViewById<View>(R.id.btnOeffnen).setOnClickListener { dateiAuswaehlen() }
        findViewById<View>(R.id.btnRechts).setOnClickListener { drehen(90) }
        findViewById<View>(R.id.btn180).setOnClickListener { drehen(180) }
        findViewById<View>(R.id.btnLinks).setOnClickListener { drehen(-90) }
        btnZurueck.setOnClickListener { seiteWechseln(seite - 1) }
        btnVor.setOnClickListener { seiteWechseln(seite + 1) }
        btnDrucken.setOnClickListener { drucken() }
        zoomKnoepfe.forEachIndexed { i, k ->
            k.setOnClickListener { zoomSetzen(zoomKnopfWert(i).toFloat()) }
            k.setOnLongClickListener { zoomKnopfAendern(i); true }
        }
        zoomKnoepfeBeschriften()

        // Zuletzt eingestellter Zoom gilt als Standard – auch nach einem Neustart.
        ansicht.setzeStartZoom(einstellungen.getFloat(KEY_ZOOM, 100f))
        zoomKnoepfeMarkieren()
        ansicht.beiZoomAenderung = { zoomGemerkt(it.toFloat()) }
        ansicht.beiSeitenWischen = { seiteWechseln(seite + it) }

        ansicht.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            if (r - l != or - ol || b - t != ob - ot) seiteAnzeigen(nachOben = false)
        }
        seitenbereich.addOnLayoutChangeListener { _, l, _, r, _, ol, _, or, _ ->
            if (r - l != or - ol) seitenanzeigeAnpassen()
        }

        val start: Uri? = savedInstanceState?.getString(KEY_URI)?.let(Uri::parse)
            ?: uriAusIntent(intent)
            ?: letztesDokument()
        if (savedInstanceState != null) {
            seite = savedInstanceState.getInt(KEY_SEITE, 0)
            savedInstanceState.getIntArray(KEY_DREH_SEITEN)?.zip(savedInstanceState.getIntArray(KEY_DREH_GRAD) ?: IntArray(0))
                ?.forEach { (s, g) -> drehungen[s] = g }
        }
        oberflaecheAktualisieren()
        if (start != null) oeffnen(start, behalteZustand = savedInstanceState != null)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        uriAusIntent(intent)?.let { oeffnen(it) }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        dokument?.let { outState.putString(KEY_URI, it.toString()) }
        outState.putInt(KEY_SEITE, seite)
        outState.putIntArray(KEY_DREH_SEITEN, drehungen.keys.toIntArray())
        outState.putIntArray(KEY_DREH_GRAD, drehungen.keys.map { drehungen[it]!! }.toIntArray())
    }

    override fun onDestroy() {
        val alt = pdf
        pdf = null
        hintergrund.execute { try { alt?.close() } catch (_: Exception) {} }
        hintergrund.shutdown()
        super.onDestroy()
    }

    @Deprecated("Activity-API ohne AndroidX")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_OEFFNEN && resultCode == RESULT_OK) {
            val uri = data?.data ?: return
            try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                einstellungen.edit().putString(KEY_LETZTES, uri.toString()).apply()
            } catch (_: SecurityException) {
                // Nicht jeder Anbieter erlaubt dauerhaften Zugriff – dann nur für diese Sitzung.
            }
            oeffnen(uri)
        }
    }

    // ---------------------------------------------------------------- Dokument

    private fun dateiAuswaehlen() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/pdf"
        }
        @Suppress("DEPRECATION")
        startActivityForResult(intent, REQ_OEFFNEN)
    }

    private fun uriAusIntent(intent: Intent?): Uri? = when (intent?.action) {
        Intent.ACTION_VIEW -> intent.data
        Intent.ACTION_SEND -> {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri
        }
        else -> null
    }

    private fun letztesDokument(): Uri? {
        val text = einstellungen.getString(KEY_LETZTES, null) ?: return null
        val uri = Uri.parse(text)
        val erlaubt = contentResolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission }
        return if (erlaubt) uri else null
    }

    private fun oeffnen(uri: Uri, behalteZustand: Boolean = false, passwort: String? = null) {
        schliessen()
        if (!behalteZustand) {
            seite = 0
            drehungen.clear()
        }
        try {
            val fd = contentResolver.openFileDescriptor(uri, "r") ?: throw IllegalStateException()
            val neu = try {
                pdfium.newDocument(fd, passwort)
            } catch (e: Exception) {
                try { fd.close() } catch (_: Exception) {}
                throw e
            }
            pdf = neu
            seitenzahl = neu.getPageCount()
            dokument = uri
            dateiname.text = anzeigeName(uri)
            seite = seite.coerceIn(0, max(0, seitenzahl - 1))
        } catch (e: PdfPasswordException) {
            passwortAbfragen(uri, behalteZustand, falsch = passwort != null)
        } catch (e: Exception) {
            Toast.makeText(this, R.string.fehler_oeffnen, Toast.LENGTH_LONG).show()
        }
        oberflaecheAktualisieren()
        seiteAnzeigen(nachOben = true)
    }

    private fun passwortAbfragen(uri: Uri, behalteZustand: Boolean, falsch: Boolean) {
        val feld = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            hint = getString(R.string.passwort_hinweis)
            imeOptions = EditorInfo.IME_ACTION_DONE
            isSingleLine = true
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(if (falsch) R.string.passwort_falsch else R.string.passwort_titel)
            .setMessage(anzeigeName(uri))
            .setView(rahmen(feld))
            .setPositiveButton(R.string.oeffnen) { _, _ -> oeffnen(uri, behalteZustand, feld.text.toString()) }
            .setNegativeButton(R.string.abbrechen, null)
            .create()
        feld.setOnEditorActionListener { _, aktion, _ ->
            if (aktion == EditorInfo.IME_ACTION_DONE) {
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick(); true
            } else false
        }
        dialog.show()
        feld.requestFocus()
    }

    private fun schliessen() {
        auftrag++
        val alt = pdf
        pdf = null
        seitenzahl = 0
        dokument = null
        dateiname.text = getString(R.string.kein_dokument)
        ansicht.setzeBild(null, nachOben = true)
        dargestellteBreite = 0
        if (alt != null) hintergrund.execute { try { alt.close() } catch (_: Exception) {} }
    }

    private fun anzeigeName(uri: Uri): String {
        try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0)?.let { return it }
            }
        } catch (_: Exception) {}
        return uri.lastPathSegment ?: getString(R.string.app_name)
    }

    // ---------------------------------------------------------------- Bedienung

    private fun drehen(grad: Int) {
        if (pdf == null) return
        drehungen[seite] = ((drehungen[seite] ?: 0) + grad + 360) % 360
        seiteAnzeigen(nachOben = true)
    }

    private fun seiteWechseln(neu: Int) {
        if (pdf == null || neu !in 0 until seitenzahl || neu == seite) return
        seite = neu
        oberflaecheAktualisieren()
        seiteAnzeigen(nachOben = true)
    }

    // ---------------------------------------------------------------- Zoom

    private fun zoomKnopfWert(i: Int): Int =
        einstellungen.getInt(if (i == 0) KEY_ZOOM_KNOPF1 else KEY_ZOOM_KNOPF2, if (i == 0) 50 else 100)

    private fun zoomKnoepfeBeschriften() {
        zoomKnoepfe.forEachIndexed { i, k ->
            val w = zoomKnopfWert(i)
            k.text = getString(R.string.zoom_prozent, w)
            k.contentDescription = getString(R.string.zoom_beschreibung, w)
        }
        zoomKnoepfeMarkieren()
    }

    private fun zoomKnoepfeMarkieren() {
        val aktuell = ansicht.zoom.roundToInt()
        zoomKnoepfe.forEachIndexed { i, k -> k.isSelected = zoomKnopfWert(i) == aktuell }
    }

    private fun zoomSetzen(prozent: Float) {
        ansicht.setzeZoom(prozent)
        zoomGemerkt(ansicht.zoom)
    }

    /** Merkt den aktuellen Zoom dauerhaft und rendert bei Bedarf schärfer. */
    private fun zoomGemerkt(prozent: Float) {
        einstellungen.edit().putFloat(KEY_ZOOM, prozent).apply()
        zoomKnoepfeMarkieren()
        val noetig = zielBreite()
        if (dargestellteBreite == 0 || abs(noetig - dargestellteBreite) > dargestellteBreite * 0.2f) {
            seiteAnzeigen(nachOben = false)
        }
    }

    private fun zoomKnopfAendern(i: Int) {
        val feld = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(zoomKnopfWert(i).toString())
            hint = getString(R.string.zoom_aendern_hinweis)
            selectAll()
            isSingleLine = true
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.zoom_aendern_titel)
            .setView(rahmen(feld))
            .setPositiveButton(R.string.speichern, null)
            .setNegativeButton(R.string.verwerfen, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val wert = feld.text.toString().toIntOrNull()
                if (wert == null || wert < ZoomAnsicht.MIN_ZOOM || wert > ZoomAnsicht.MAX_ZOOM) {
                    feld.error = getString(R.string.zoom_ungueltig)
                } else {
                    einstellungen.edit().putInt(if (i == 0) KEY_ZOOM_KNOPF1 else KEY_ZOOM_KNOPF2, wert).apply()
                    zoomKnoepfeBeschriften()
                    zoomSetzen(wert.toFloat())
                    dialog.dismiss()
                }
            }
        }
        dialog.show()
        feld.requestFocus()
    }

    private fun rahmen(feld: View): View {
        val abstand = (20 * resources.displayMetrics.density).roundToInt()
        return FrameLayout(this).apply {
            setPadding(abstand, abstand / 2, abstand, 0)
            addView(feld)
        }
    }

    // ---------------------------------------------------------------- Oberfläche

    private fun oberflaecheAktualisieren() {
        val offen = pdf != null && seitenzahl > 0
        hinweis.visibility = if (offen) View.GONE else View.VISIBLE
        drehKnoepfe.forEach { it.isEnabled = offen; it.alpha = if (offen) 1f else 0.4f }
        btnDrucken.isEnabled = offen
        btnDrucken.alpha = if (offen) 1f else 0.3f
        btnZurueck.isEnabled = offen && seite > 0
        btnVor.isEnabled = offen && seite < seitenzahl - 1
        btnZurueck.alpha = if (btnZurueck.isEnabled) 1f else 0.3f
        btnVor.alpha = if (btnVor.isEnabled) 1f else 0.3f
        seitenanzeigeAnpassen()
    }

    /** „Seite 2/6“, bei Platzmangel „2/6“, notfalls ausgeblendet. */
    private fun seitenanzeigeAnpassen() {
        if (pdf == null || seitenzahl == 0) { seitenanzeige.text = ""; return }
        val verfuegbar = seitenbereich.width - btnZurueck.width - btnVor.width
        val lang = getString(R.string.seite_lang, seite + 1, seitenzahl)
        val kurz = getString(R.string.seite_kurz, seite + 1, seitenzahl)
        val p: Paint = seitenanzeige.paint
        val text = when {
            verfuegbar <= 0 || p.measureText(lang) <= verfuegbar -> lang
            p.measureText(kurz) <= verfuegbar -> kurz
            else -> ""
        }
        if (seitenanzeige.text.toString() != text) seitenanzeige.text = text
        seitenanzeige.visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
    }

    // ---------------------------------------------------------------- Darstellung

    /** Pixelbreite, in der die Seite beim aktuellen Zoom auf dem Bildschirm erscheint. */
    private fun zielBreite(): Int = (ansicht.width * ansicht.zoom / 100f).roundToInt()

    private fun seiteAnzeigen(nachOben: Boolean) {
        val dok = pdf ?: return
        if (ansicht.width <= 0) return
        val nr = seite
        val grad = drehungen[nr] ?: 0
        val breite = max(ansicht.width, zielBreite())
        val meinAuftrag = ++auftrag
        hintergrund.execute {
            val bild = try { seiteRendern(dok, nr, grad, breite) } catch (_: Exception) { null }
            haupt.post {
                if (meinAuftrag != auftrag || bild == null) { bild?.recycle(); return@post }
                dargestellteBreite = breite
                ansicht.setzeBild(bild, nachOben || !ansicht.hatBild)
                oberflaecheAktualisieren()
            }
        }
    }

    /**
     * Rendert eine Seite so, dass sie nach der Drehung [breite] Pixel breit ist
     * (begrenzt auf eine speicherschonende Größe).
     */
    private fun seiteRendern(dok: PdfDocument, nr: Int, grad: Int, breite: Int): Bitmap {
        dok.openPage(nr).use { p ->
            val pw = max(1, p.getPageWidthPoint())
            val ph = max(1, p.getPageHeightPoint())
            val quer = grad == 90 || grad == 270
            val sichtbarBreite = if (quer) ph else pw
            var faktor = breite.toFloat() / sichtbarBreite
            val pixel = pw * faktor * ph * faktor
            if (pixel > MAX_PIXEL) faktor *= sqrt(MAX_PIXEL / pixel)
            val laengste = max(pw, ph) * faktor
            if (laengste > MAX_KANTE) faktor *= MAX_KANTE / laengste
            val w = max(1, (pw * faktor).roundToInt())
            val h = max(1, (ph * faktor).roundToInt())
            val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            b.eraseColor(Color.WHITE)
            p.renderPageBitmap(b, 0, 0, w, h, renderAnnot = true)
            if (grad == 0) return b
            val m = Matrix().apply { postRotate(grad.toFloat()) }
            return Bitmap.createBitmap(b, 0, 0, w, h, m, true).also { if (it !== b) b.recycle() }
        }
    }

    // ---------------------------------------------------------------- Drucken

    private fun drucken() {
        val dok = pdf ?: return
        val name = dateiname.text.toString().removeSuffix(".pdf").removeSuffix(".PDF")
        val adapter = DruckAdapter(
            this, name, seitenzahl, HashMap(drehungen), hintergrund,
            seitenGroesse = { nr -> dok.openPage(nr).use { it.getPageWidthPoint() to it.getPageHeightPoint() } },
            rendern = { nr, grad, breite -> seiteRendern(dok, nr, grad, breite) }
        )
        val drucker = getSystemService(PRINT_SERVICE) as PrintManager
        try {
            drucker.print(name, adapter, PrintAttributes.Builder().build())
        } catch (_: Exception) {
            Toast.makeText(this, R.string.druck_fehler, Toast.LENGTH_LONG).show()
        }
    }

    // ---------------------------------------------------------------- Ränder

    /** Kopf- und Fußzeile von Statusleiste und Navigationsleiste freihalten (Android 15: randlos). */
    private fun randAbstaendeSetzen() {
        val kopf = findViewById<View>(R.id.kopfzeile)
        val fuss = findViewById<View>(R.id.fusszeile)
        val kopfOben = kopf.paddingTop
        val fussUnten = fuss.paddingBottom
        findViewById<View>(R.id.wurzel).setOnApplyWindowInsetsListener { v, insets ->
            val oben: Int
            val unten: Int
            val links: Int
            val rechts: Int
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                val i = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                oben = i.top; unten = i.bottom; links = i.left; rechts = i.right
            } else {
                @Suppress("DEPRECATION")
                oben = insets.systemWindowInsetTop
                @Suppress("DEPRECATION")
                unten = insets.systemWindowInsetBottom
                @Suppress("DEPRECATION")
                links = insets.systemWindowInsetLeft
                @Suppress("DEPRECATION")
                rechts = insets.systemWindowInsetRight
            }
            kopf.setPadding(kopf.paddingLeft, kopfOben + oben, kopf.paddingRight, kopf.paddingBottom)
            fuss.setPadding(fuss.paddingLeft, fuss.paddingTop, fuss.paddingRight, fussUnten + unten)
            v.setPadding(links, 0, rechts, 0)
            insets
        }
    }

    companion object {
        private const val REQ_OEFFNEN = 1
        private const val MAX_KANTE = 4096f
        private const val MAX_PIXEL = 12_000_000f
        private const val KEY_URI = "uri"
        private const val KEY_SEITE = "seite"
        private const val KEY_DREH_SEITEN = "drehSeiten"
        private const val KEY_DREH_GRAD = "drehGrad"
        private const val KEY_LETZTES = "letztesDokument"
        private const val KEY_ZOOM = "zoom"
        private const val KEY_ZOOM_KNOPF1 = "zoomKnopf1"
        private const val KEY_ZOOM_KNOPF2 = "zoomKnopf2"
    }
}
