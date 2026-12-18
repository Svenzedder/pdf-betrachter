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
import android.provider.DocumentsContract
import android.provider.Settings
import android.Manifest
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import java.io.File
import java.io.FileInputStream
import android.provider.OpenableColumns
import android.text.InputType
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.BaseAdapter
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ListView
import android.widget.SeekBar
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
    /** Passwort des geöffneten Dokuments (nur im Speicher), für erneutes Öffnen nach dem Verschieben. */
    private var aktuellesPasswort: String? = null
    /** Ordner, für den gerade eine Freigabe angefragt wird. */
    private var wartendeFreigabe: Ordner? = null
    private val ordnerliste by lazy { Ordnerliste(this) }

    /** Wie das geöffnete Dokument gelöscht werden kann. */
    private enum class LoeschWeg { ANBIETER, PFAD, KEINER }
    private var loeschWeg = LoeschWeg.KEINER
    private var dateiPfad: String? = null
    private var dateiGroesse = -1L
    /** Aktion, die nach Erteilen des Rechts „Zugriff auf alle Dateien“ fortgesetzt wird. */
    private var nachRecht: (() -> Unit)? = null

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
    private lateinit var btnLoeschen: ImageButton
    private lateinit var btnVerschieben: ImageButton
    private lateinit var drehLeiste: View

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
        btnLoeschen = findViewById(R.id.btnLoeschen)
        btnVerschieben = findViewById(R.id.btnVerschieben)
        drehLeiste = findViewById(R.id.drehLeiste)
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
        btnLoeschen.setOnClickListener { loeschenFragen() }
        btnVerschieben.setOnClickListener { verschiebenStarten() }
        findViewById<View>(R.id.btnFavoriten).setOnClickListener { ordnerDialog() }
        findViewById<View>(R.id.btnEinstellungen).setOnClickListener {
            startActivity(Intent(this, EinstellungenActivity::class.java))
        }
        drehKnoepfe.forEach { verschiebbarMachen(it) }
        findViewById<View>(R.id.anzeige).addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            if (r - l != or - ol || b - t != ob - ot) drehLeistePositionieren()
        }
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
        if (resultCode != RESULT_OK) { wartendeFreigabe = null; return }
        val uri = data?.data ?: return
        when (requestCode) {
            REQ_OEFFNEN -> {
                Dokumente.freigabeUebernehmen(this, uri)
                Dokumente.elternOrdner(uri)?.let { ordnerliste.merken(it) }
                oeffnen(uri)
            }
            REQ_ORDNER -> {
                Dokumente.freigabeUebernehmen(this, uri)
                val o = Dokumente.ordnerAusBaum(contentResolver, uri)
                wartendeFreigabe = null
                ordnerliste.merken(o)
                ordnerAnzeigen(uri, listOf(o.dokumentId))
            }
            REQ_VERSCHIEBEN -> {
                Dokumente.freigabeUebernehmen(this, uri)
                verschieben(uri)
            }
        }
    }

    // ---------------------------------------------------------------- Dokument

    private fun dateiAuswaehlen() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/pdf"
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
            )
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
        val erlaubt = contentResolver.persistedUriPermissions.any {
            it.isReadPermission && (it.uri == uri || (DocumentsContract.isTreeUri(it.uri) && uri.toString().startsWith(it.uri.toString())))
        }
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
            aktuellesPasswort = passwort
            einstellungen.edit().putString(KEY_LETZTES, uri.toString()).apply()
            loeschWegErmitteln(uri)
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

    /** Langer Druck auf einen Zoom-Knopf: aktuelle Zoomstufe als Vorschlag, Eingabefeld und Schiebeleiste. */
    private fun zoomKnopfAendern(i: Int) {
        val inhalt = LayoutInflater.from(this).inflate(R.layout.dialog_zoom, null)
        val feld = inhalt.findViewById<EditText>(R.id.zoomFeld)
        val leiste = inhalt.findViewById<SeekBar>(R.id.zoomLeiste)
        val min = ZoomAnsicht.MIN_ZOOM.toInt()
        val max = ZoomAnsicht.MAX_ZOOM.toInt()
        val start = ansicht.zoom.roundToInt().coerceIn(min, max)
        leiste.max = max - min
        leiste.progress = start - min
        feld.setText(start.toString())
        feld.setSelection(feld.text.length)
        var intern = false
        leiste.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, wert: Int, vomNutzer: Boolean) {
                if (!vomNutzer || intern) return
                intern = true
                feld.setText((wert + min).toString())
                feld.setSelection(feld.text.length)
                feld.error = null
                intern = false
            }
            override fun onStartTrackingTouch(s: SeekBar) {}
            override fun onStopTrackingTouch(s: SeekBar) {}
        })
        feld.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(e: android.text.Editable?) {
                if (intern) return
                val w = e?.toString()?.toIntOrNull() ?: return
                if (w in min..max) { intern = true; leiste.progress = w - min; intern = false }
            }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.zoom_aendern_titel)
            .setView(inhalt)
            .setPositiveButton(R.string.speichern, null)
            .setNegativeButton(R.string.verwerfen, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val wert = feld.text.toString().toIntOrNull()
                if (wert == null || wert < min || wert > max) {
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
        listOf(btnDrucken, btnVerschieben).forEach {
            it.isEnabled = offen
            it.alpha = if (offen) 1f else 0.3f
        }
        // Cloud-Dateien und Anhänge ohne Speicherort lassen sich nicht löschen: Knopf ausgegraut.
        btnLoeschen.isEnabled = offen && loeschWeg != LoeschWeg.KEINER
        btnLoeschen.alpha = if (btnLoeschen.isEnabled) 1f else 0.3f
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

    // ---------------------------------------------------------------- Dreh-Knöpfe verschieben

    /** Langer Druck auf einen Dreh-Knopf: die Knopfleiste folgt dem Finger und bleibt dort stehen. */
    private fun verschiebbarMachen(knopf: View) {
        val wartezeit = ViewConfiguration.getLongPressTimeout().toLong()
        val toleranz = ViewConfiguration.get(this).scaledTouchSlop
        var ziehen = false
        var startX = 0f
        var startY = 0f
        var leisteX = 0f
        var leisteY = 0f
        val langDruck = Runnable {
            ziehen = true
            knopf.isPressed = false
            knopf.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            drehLeiste.alpha = 0.85f
        }
        knopf.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    ziehen = false
                    startX = e.rawX; startY = e.rawY
                    leisteX = drehLeiste.x; leisteY = drehLeiste.y
                    knopf.postDelayed(langDruck, wartezeit)
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!ziehen) {
                        if (abs(e.rawX - startX) > toleranz || abs(e.rawY - startY) > toleranz) knopf.removeCallbacks(langDruck)
                        false
                    } else {
                        val eltern = drehLeiste.parent as View
                        drehLeiste.x = (leisteX + e.rawX - startX).coerceIn(0f, (eltern.width - drehLeiste.width).toFloat().coerceAtLeast(0f))
                        drehLeiste.y = (leisteY + e.rawY - startY).coerceIn(0f, (eltern.height - drehLeiste.height).toFloat().coerceAtLeast(0f))
                        true
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    knopf.removeCallbacks(langDruck)
                    if (ziehen) {
                        ziehen = false
                        drehLeiste.alpha = 1f
                        drehLeistePositionSpeichern()
                        true
                    } else false
                }
                else -> ziehen
            }
        }
    }

    private fun drehLeistePositionSpeichern() {
        val eltern = drehLeiste.parent as View
        val frei = eltern.width - drehLeiste.width
        val freiY = eltern.height - drehLeiste.height
        // Als Anteil speichern, damit die Position auch nach dem Drehen des Handys passt.
        einstellungen.edit()
            .putFloat(KEY_LEISTE_X, if (frei > 0) drehLeiste.x / frei else 1f)
            .putFloat(KEY_LEISTE_Y, if (freiY > 0) drehLeiste.y / freiY else 0f)
            .apply()
    }

    private fun drehLeistePositionieren() {
        if (!einstellungen.contains(KEY_LEISTE_X)) return
        drehLeiste.post {
            val eltern = drehLeiste.parent as View
            val frei = (eltern.width - drehLeiste.width).coerceAtLeast(0)
            val freiY = (eltern.height - drehLeiste.height).coerceAtLeast(0)
            drehLeiste.x = einstellungen.getFloat(KEY_LEISTE_X, 1f).coerceIn(0f, 1f) * frei
            drehLeiste.y = einstellungen.getFloat(KEY_LEISTE_Y, 0f).coerceIn(0f, 1f) * freiY
        }
    }

    // ---------------------------------------------------------------- Ordner und Favoriten

    private sealed class Zeile {
        class Ueberschrift(val text: String) : Zeile()
        class OrdnerZeile(val ordner: Ordner, val favorit: Boolean) : Zeile()
        object Waehlen : Zeile()
        object Hoch : Zeile()
        class EintragZeile(val eintrag: Dokumente.Eintrag) : Zeile()
        class Hinweis(val text: String) : Zeile()
    }

    private inner class ZeilenAdapter(var zeilen: List<Zeile>) : BaseAdapter() {
        override fun getCount() = zeilen.size
        override fun getItem(position: Int) = zeilen[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getViewTypeCount() = 2
        override fun getItemViewType(position: Int) = if (zeilen[position] is Zeile.Ueberschrift || zeilen[position] is Zeile.Hinweis) 0 else 1
        override fun isEnabled(position: Int) = getItemViewType(position) == 1

        override fun getView(position: Int, alt: View?, eltern: ViewGroup): View {
            val z = zeilen[position]
            if (getItemViewType(position) == 0) {
                val tv = (alt ?: LayoutInflater.from(this@MainActivity).inflate(R.layout.zeile_ueberschrift, eltern, false)) as TextView
                tv.text = if (z is Zeile.Ueberschrift) z.text else (z as Zeile.Hinweis).text
                tv.isAllCaps = z is Zeile.Ueberschrift
                return tv
            }
            val v = alt ?: LayoutInflater.from(this@MainActivity).inflate(R.layout.zeile, eltern, false)
            val symbol = v.findViewById<ImageView>(R.id.zeileSymbol)
            val titel = v.findViewById<TextView>(R.id.zeileTitel)
            val unter = v.findViewById<TextView>(R.id.zeileUntertitel)
            when (z) {
                is Zeile.OrdnerZeile -> {
                    symbol.setImageResource(if (z.favorit) R.drawable.ic_stern_voll else R.drawable.ic_ordner_blau)
                    titel.text = z.ordner.name
                    unter.text = z.ordner.pfad
                    unter.visibility = View.VISIBLE
                }
                is Zeile.Waehlen -> {
                    symbol.setImageResource(R.drawable.ic_plus_blau)
                    titel.text = getString(R.string.ordner_waehlen)
                    unter.visibility = View.GONE
                }
                is Zeile.Hoch -> {
                    symbol.setImageResource(R.drawable.ic_hoch_blau)
                    titel.text = getString(R.string.ordner_hoch)
                    unter.visibility = View.GONE
                }
                is Zeile.EintragZeile -> {
                    symbol.setImageResource(if (z.eintrag.istOrdner) R.drawable.ic_ordner_blau else R.drawable.ic_datei_blau)
                    titel.text = z.eintrag.name
                    unter.visibility = View.GONE
                }
                else -> {}
            }
            return v
        }
    }

    private fun ordnerZeilen(): List<Zeile> {
        val zeilen = ArrayList<Zeile>()
        val fav = ordnerliste.favoriten()
        if (fav.isNotEmpty()) {
            zeilen.add(Zeile.Ueberschrift(getString(R.string.ordner_favoriten)))
            fav.forEach { zeilen.add(Zeile.OrdnerZeile(it, true)) }
        }
        val letzte = ordnerliste.letzte()
        if (letzte.isNotEmpty()) {
            zeilen.add(Zeile.Ueberschrift(getString(R.string.ordner_letzte)))
            letzte.forEach { zeilen.add(Zeile.OrdnerZeile(it, false)) }
        }
        zeilen.add(Zeile.Waehlen)
        zeilen.add(Zeile.Hinweis(getString(R.string.ordner_hinweis)))
        return zeilen
    }

    /** Stern-Knopf: Favoriten und zuletzt genutzte Ordner. */
    private fun ordnerDialog() {
        val adapter = ZeilenAdapter(ordnerZeilen())
        val liste = ListView(this).apply { this.adapter = adapter; divider = null }
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.ordner_titel)
            .setView(liste)
            .setNegativeButton(R.string.schliessen, null)
            .create()
        liste.setOnItemClickListener { _, _, pos, _ ->
            when (val z = adapter.zeilen[pos]) {
                is Zeile.OrdnerZeile -> { dialog.dismiss(); ordnerOeffnen(z.ordner) }
                is Zeile.Waehlen -> {
                    dialog.dismiss()
                    @Suppress("DEPRECATION")
                    startActivityForResult(Dokumente.ordnerAuswahlIntent(null), REQ_ORDNER)
                }
                else -> {}
            }
        }
        liste.setOnItemLongClickListener { _, v, pos, _ ->
            val z = adapter.zeilen[pos] as? Zeile.OrdnerZeile ?: return@setOnItemLongClickListener false
            ordnerliste.favoritUmschalten(z.ordner)
            v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            Toast.makeText(this, if (z.favorit) R.string.favorit_entfernt else R.string.favorit_gesetzt, Toast.LENGTH_SHORT).show()
            adapter.zeilen = ordnerZeilen()
            adapter.notifyDataSetChanged()
            true
        }
        dialog.show()
    }

    /** Ordner öffnen: mit vorhandener Freigabe direkt, sonst einmal freigeben lassen. */
    private fun ordnerOeffnen(o: Ordner) {
        val baum = Dokumente.freigabeFuer(this, o)
        if (baum != null) {
            ordnerliste.merken(o)
            ordnerAnzeigen(baum, listOf(o.dokumentId))
        } else {
            wartendeFreigabe = o
            @Suppress("DEPRECATION")
            startActivityForResult(Dokumente.ordnerAuswahlIntent(o), REQ_ORDNER)
        }
    }

    /** Zeigt Unterordner und PDFs; [pfad] ist der Weg vom freigegebenen Ordner bis hierher. */
    private fun ordnerAnzeigen(baum: Uri, pfad: List<String>) {
        val id = pfad.last()
        val eintraege = try {
            Dokumente.inhalt(contentResolver, baum, id)
        } catch (_: Exception) {
            Toast.makeText(this, R.string.ordner_fehler, Toast.LENGTH_LONG).show()
            return
        }
        val zeilen = ArrayList<Zeile>()
        if (pfad.size > 1) zeilen.add(Zeile.Hoch)
        eintraege.forEach { zeilen.add(Zeile.EintragZeile(it)) }
        if (eintraege.isEmpty()) zeilen.add(Zeile.Hinweis(getString(R.string.ordner_leer)))
        val adapter = ZeilenAdapter(zeilen)
        val liste = ListView(this).apply { this.adapter = adapter; divider = null }
        val titel = Dokumente.anzeigeName(contentResolver, DocumentsContract.buildDocumentUriUsingTree(baum, id))
            ?: getString(R.string.ordner_titel)
        val dialog = AlertDialog.Builder(this)
            .setTitle(titel)
            .setView(liste)
            .setNegativeButton(R.string.schliessen, null)
            .create()
        liste.setOnItemClickListener { _, _, pos, _ ->
            when (val z = adapter.zeilen[pos]) {
                is Zeile.Hoch -> { dialog.dismiss(); ordnerAnzeigen(baum, pfad.dropLast(1)) }
                is Zeile.EintragZeile -> {
                    dialog.dismiss()
                    if (z.eintrag.istOrdner) {
                        ordnerAnzeigen(baum, pfad + z.eintrag.id)
                    } else {
                        ordnerliste.merken(Dokumente.ordnerAusBaum(contentResolver, baum, id))
                        oeffnen(DocumentsContract.buildDocumentUriUsingTree(baum, z.eintrag.id))
                    }
                }
                else -> {}
            }
        }
        dialog.show()
    }

    // ---------------------------------------------------------------- Löschen und Verschieben

    private fun loeschWegErmitteln(uri: Uri) {
        dateiGroesse = Dokumente.groesse(contentResolver, uri)
        dateiPfad = null
        loeschWeg = when {
            Dokumente.darfLoeschen(this, uri) == true -> LoeschWeg.ANBIETER
            else -> {
                dateiPfad = Dokumente.echterPfad(this, uri)
                if (dateiPfad != null) LoeschWeg.PFAD else LoeschWeg.KEINER
            }
        }
        dateiPfad?.let { p -> Dokumente.ordnerAusPfad(p)?.let { ordnerliste.merken(it) } }
    }

    private fun hatDateiRecht(): Boolean =
        if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    /** Führt [aktion] aus, sobald das Recht „Zugriff auf alle Dateien“ vorliegt (fragt einmalig danach). */
    private fun mitDateiRecht(aktion: () -> Unit) {
        if (hatDateiRecht()) { aktion(); return }
        nachRecht = aktion
        if (Build.VERSION.SDK_INT >= 30) {
            Toast.makeText(this, R.string.recht_hinweis, Toast.LENGTH_LONG).show()
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
            } catch (_: Exception) {
                startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            }
        } else {
            requestPermissions(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), REQ_RECHT)
        }
    }

    override fun onResume() {
        super.onResume()
        // Änderungen aus den Einstellungen übernehmen
        zoomKnoepfeBeschriften()
        if (einstellungen.contains(KEY_LEISTE_X)) drehLeistePositionieren() else {
            drehLeiste.translationX = 0f
            drehLeiste.translationY = 0f
        }
        val aktion = nachRecht ?: return
        if (hatDateiRecht()) { nachRecht = null; aktion() }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_RECHT) {
            val aktion = nachRecht
            nachRecht = null
            if (hatDateiRecht()) aktion?.invoke() else Toast.makeText(this, R.string.recht_fehlt, Toast.LENGTH_LONG).show()
        }
    }

    private fun loeschenFragen() {
        val uri = dokument ?: return
        if (loeschWeg == LoeschWeg.KEINER) return
        AlertDialog.Builder(this)
            .setTitle(R.string.loeschen)
            .setMessage(getString(R.string.loeschen_frage, dateiname.text))
            .setPositiveButton(R.string.loeschen_knopf) { _, _ ->
                if (loeschWeg == LoeschWeg.PFAD) mitDateiRecht { loeschen(uri) } else loeschen(uri)
            }
            .setNegativeButton(R.string.abbrechen, null)
            .show()
    }

    /** Dokument schließen, kurz warten, bis die Sperre aufgehoben ist, dann löschen. */
    private fun loeschen(uri: Uri) {
        val passwort = aktuellesPasswort
        val weg = loeschWeg
        val pfad = dateiPfad
        val groesse = dateiGroesse
        schliessen()
        hintergrund.execute {
            val ok = original(uri, weg, pfad, groesse)
            haupt.post {
                if (ok) {
                    if (einstellungen.getString(KEY_LETZTES, null) == uri.toString()) {
                        einstellungen.edit().remove(KEY_LETZTES).apply()
                    }
                    seite = 0
                    drehungen.clear()
                    oberflaecheAktualisieren()
                    Toast.makeText(this, R.string.geloescht, Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, R.string.loeschen_fehler, Toast.LENGTH_LONG).show()
                    oeffnen(uri, behalteZustand = true, passwort = passwort)
                }
            }
        }
    }

    /** Löscht das Original auf dem passenden Weg (läuft im Hintergrund). */
    private fun original(uri: Uri, weg: LoeschWeg, pfad: String?, groesse: Long): Boolean = when (weg) {
        LoeschWeg.ANBIETER -> Dokumente.loeschenMitWarten(contentResolver, uri)
        LoeschWeg.PFAD -> pfad != null && Dokumente.pfadLoeschenMitWarten(pfad, groesse).also { ok ->
            if (ok) MediaScannerConnection.scanFile(this, arrayOf(pfad), null, null)
        }
        LoeschWeg.KEINER -> false
    }

    private fun verschiebenStarten() {
        val uri = dokument ?: return
        val start = Dokumente.elternOrdner(uri) ?: dateiPfad?.let { Dokumente.ordnerAusPfad(it) }
        val auswahl = {
            @Suppress("DEPRECATION")
            startActivityForResult(Dokumente.ordnerAuswahlIntent(start), REQ_VERSCHIEBEN)
        }
        if (loeschWeg == LoeschWeg.PFAD) mitDateiRecht(auswahl) else auswahl()
    }

    /**
     * Kopiert die Datei in den Zielordner und löscht danach das Original.
     * Ohne Speicherort (Cloud, Anhang) wird nur kopiert – die Datei wird dort abgelegt.
     */
    private fun verschieben(baum: Uri) {
        val quelle = dokument ?: return
        val passwort = aktuellesPasswort
        val name = dateiname.text.toString()
        val ziel = Dokumente.ordnerAusBaum(contentResolver, baum)
        val weg = loeschWeg
        val pfad = dateiPfad
        val groesse = dateiGroesse
        schliessen()
        hintergrund.execute {
            var neu: Uri? = null
            val ok = try {
                val ordnerUri = DocumentsContract.buildDocumentUriUsingTree(baum, ziel.dokumentId)
                neu = DocumentsContract.createDocument(contentResolver, ordnerUri, "application/pdf", name)
                    ?: throw IllegalStateException()
                val ein = if (weg == LoeschWeg.PFAD && pfad != null && File(pfad).canRead()) FileInputStream(pfad)
                else contentResolver.openInputStream(quelle)!!
                ein.use { contentResolver.openOutputStream(neu!!)!!.use { aus -> it.copyTo(aus) } }
                when {
                    weg == LoeschWeg.KEINER -> true
                    original(quelle, weg, pfad, groesse) -> true
                    else -> {
                        // Original ließ sich nicht löschen: Kopie wieder entfernen, damit nichts doppelt liegt.
                        try { DocumentsContract.deleteDocument(contentResolver, neu!!) } catch (_: Exception) {}
                        false
                    }
                }
            } catch (_: Exception) {
                neu?.let { try { DocumentsContract.deleteDocument(contentResolver, it) } catch (_: Exception) {} }
                false
            }
            haupt.post {
                if (ok && neu != null) {
                    ordnerliste.merken(ziel)
                    if (weg != LoeschWeg.KEINER) {
                        Toast.makeText(this, getString(R.string.verschoben, ziel.name), Toast.LENGTH_SHORT).show()
                    }
                    oeffnen(neu!!, behalteZustand = true, passwort = passwort)
                } else {
                    Toast.makeText(this, R.string.verschieben_fehler, Toast.LENGTH_LONG).show()
                    oeffnen(quelle, behalteZustand = true, passwort = passwort)
                }
            }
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
        private const val REQ_ORDNER = 2
        private const val REQ_VERSCHIEBEN = 3
        private const val REQ_RECHT = 4
        private const val KEY_LEISTE_X = "drehLeisteX"
        private const val KEY_LEISTE_Y = "drehLeisteY"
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
