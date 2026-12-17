package de.svenzedder.pdfbetrachter

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * PDF-Betrachter: zeigt ein PDF seitenweise an.
 * Drei Knöpfe oben rechts drehen die aktuell sichtbare Seite
 * (90° im Uhrzeigersinn, 180°, 90° gegen den Uhrzeigersinn).
 * Die Drehung gilt nur für die Anzeige, die Datei wird nicht verändert.
 */
class MainActivity : Activity() {

    private var dokument: Uri? = null
    private var dateiDeskriptor: ParcelFileDescriptor? = null
    private var renderer: PdfRenderer? = null
    private var seite = 0
    /** Drehung je Seite in Grad (0, 90, 180, 270). */
    private val drehungen = HashMap<Int, Int>()
    private var aktuellesBild: Bitmap? = null

    private lateinit var seitenbild: ImageView
    private lateinit var hinweis: TextView
    private lateinit var dateiname: TextView
    private lateinit var seitenanzeige: TextView
    private lateinit var drehKnoepfe: List<View>
    private lateinit var btnZurueck: ImageButton
    private lateinit var btnVor: ImageButton

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        seitenbild = findViewById(R.id.seitenbild)
        hinweis = findViewById(R.id.hinweis)
        dateiname = findViewById(R.id.dateiname)
        seitenanzeige = findViewById(R.id.seitenanzeige)
        btnZurueck = findViewById(R.id.btnZurueck)
        btnVor = findViewById(R.id.btnVor)
        drehKnoepfe = listOf(findViewById(R.id.btnRechts), findViewById(R.id.btn180), findViewById(R.id.btnLinks))

        randAbstaendeSetzen()

        findViewById<View>(R.id.btnOeffnen).setOnClickListener { dateiAuswaehlen() }
        findViewById<View>(R.id.btnRechts).setOnClickListener { drehen(90) }
        findViewById<View>(R.id.btn180).setOnClickListener { drehen(180) }
        findViewById<View>(R.id.btnLinks).setOnClickListener { drehen(-90) }
        btnZurueck.setOnClickListener { seiteWechseln(seite - 1) }
        btnVor.setOnClickListener { seiteWechseln(seite + 1) }
        wischenEinrichten()

        // Neu zeichnen, sobald die Größe des Anzeigebereichs feststeht oder sich ändert (Drehen des Handys).
        seitenbild.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            if (r - l != or - ol || b - t != ob - ot) seiteAnzeigen()
        }

        val start: Uri? = savedInstanceState?.getString(KEY_URI)?.let(Uri::parse)
            ?: uriAusIntent(intent)
            ?: letztesDokument()
        if (savedInstanceState != null) {
            seite = savedInstanceState.getInt(KEY_SEITE, 0)
            savedInstanceState.getIntArray(KEY_DREH_SEITEN)?.zip(savedInstanceState.getIntArray(KEY_DREH_GRAD) ?: IntArray(0))
                ?.forEach { (s, g) -> drehungen[s] = g }
        }
        if (start != null) oeffnen(start, behalteZustand = savedInstanceState != null) else oberflaecheAktualisieren()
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
        schliessen()
        super.onDestroy()
    }

    @Deprecated("Activity-API ohne AndroidX")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_OEFFNEN && resultCode == RESULT_OK) {
            val uri = data?.data ?: return
            try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                getPreferences(MODE_PRIVATE).edit().putString(KEY_LETZTES, uri.toString()).apply()
            } catch (_: SecurityException) {
                // Nicht jeder Anbieter erlaubt dauerhaften Zugriff – dann eben nur für diese Sitzung.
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
        val text = getPreferences(MODE_PRIVATE).getString(KEY_LETZTES, null) ?: return null
        val uri = Uri.parse(text)
        val erlaubt = contentResolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission }
        return if (erlaubt) uri else null
    }

    private fun oeffnen(uri: Uri, behalteZustand: Boolean = false) {
        schliessen()
        if (!behalteZustand) {
            seite = 0
            drehungen.clear()
        }
        try {
            val fd = contentResolver.openFileDescriptor(uri, "r") ?: throw IllegalStateException()
            dateiDeskriptor = fd
            renderer = PdfRenderer(fd)
            dokument = uri
            dateiname.text = anzeigeName(uri)
            seite = seite.coerceIn(0, max(0, (renderer?.pageCount ?: 1) - 1))
        } catch (e: SecurityException) {
            fehler(R.string.fehler_passwort)
        } catch (e: Exception) {
            fehler(R.string.fehler_oeffnen)
        }
        oberflaecheAktualisieren()
        seiteAnzeigen()
    }

    private fun fehler(text: Int) {
        schliessen()
        Toast.makeText(this, text, Toast.LENGTH_LONG).show()
    }

    private fun schliessen() {
        try { renderer?.close() } catch (_: Exception) {}
        try { dateiDeskriptor?.close() } catch (_: Exception) {}
        renderer = null
        dateiDeskriptor = null
        dokument = null
        dateiname.text = getString(R.string.kein_dokument)
        seitenbild.setImageDrawable(null)
        aktuellesBild?.recycle()
        aktuellesBild = null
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
        if (renderer == null) return
        drehungen[seite] = ((drehungen[seite] ?: 0) + grad + 360) % 360
        seiteAnzeigen()
    }

    private fun seiteWechseln(neu: Int) {
        val anzahl = renderer?.pageCount ?: return
        if (neu !in 0 until anzahl || neu == seite) return
        seite = neu
        oberflaecheAktualisieren()
        seiteAnzeigen()
    }

    private fun wischenEinrichten() {
        val erkenner = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                val start = e1 ?: return false
                val dx = e2.x - start.x
                val dy = e2.y - start.y
                if (abs(dx) > abs(dy) && abs(dx) > 120 && abs(vx) > 300) {
                    seiteWechseln(if (dx < 0) seite + 1 else seite - 1)
                    return true
                }
                return false
            }
        })
        findViewById<View>(R.id.anzeige).setOnTouchListener { v, e ->
            if (e.action == MotionEvent.ACTION_UP) v.performClick()
            erkenner.onTouchEvent(e)
        }
    }

    private fun oberflaecheAktualisieren() {
        val anzahl = renderer?.pageCount ?: 0
        val offen = anzahl > 0
        hinweis.visibility = if (offen) View.GONE else View.VISIBLE
        seitenanzeige.text = if (offen) getString(R.string.seite_von, seite + 1, anzahl) else ""
        drehKnoepfe.forEach { it.isEnabled = offen; it.alpha = if (offen) 1f else 0.4f }
        btnZurueck.isEnabled = offen && seite > 0
        btnVor.isEnabled = offen && seite < anzahl - 1
        btnZurueck.alpha = if (btnZurueck.isEnabled) 1f else 0.3f
        btnVor.alpha = if (btnVor.isEnabled) 1f else 0.3f
    }

    // ---------------------------------------------------------------- Darstellung

    private fun seiteAnzeigen() {
        val r = renderer ?: return
        val breite = seitenbild.width
        val hoehe = seitenbild.height
        if (breite <= 0 || hoehe <= 0) return

        val grad = drehungen[seite] ?: 0
        val quer = grad == 90 || grad == 270

        val bild = r.openPage(seite).use { p ->
            // Platz so ausnutzen, wie die Seite nach dem Drehen erscheint.
            val pw = if (quer) p.height else p.width
            val ph = if (quer) p.width else p.height
            var faktor = minOf(breite.toFloat() / pw, hoehe.toFloat() / ph) * QUALITAET
            val laengste = max(p.width, p.height) * faktor
            if (laengste > MAX_KANTE) faktor *= MAX_KANTE / laengste
            val b = Bitmap.createBitmap(
                max(1, (p.width * faktor).roundToInt()),
                max(1, (p.height * faktor).roundToInt()),
                Bitmap.Config.ARGB_8888
            )
            b.eraseColor(Color.WHITE)
            p.render(b, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            b
        }

        val gedreht = if (grad == 0) bild else {
            val m = Matrix().apply { postRotate(grad.toFloat()) }
            Bitmap.createBitmap(bild, 0, 0, bild.width, bild.height, m, true).also { bild.recycle() }
        }

        seitenbild.setImageBitmap(gedreht)
        aktuellesBild?.recycle()
        aktuellesBild = gedreht
        oberflaecheAktualisieren()
    }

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
        private const val QUALITAET = 2f
        private const val MAX_KANTE = 3000f
        private const val KEY_URI = "uri"
        private const val KEY_SEITE = "seite"
        private const val KEY_DREH_SEITEN = "drehSeiten"
        private const val KEY_DREH_GRAD = "drehGrad"
        private const val KEY_LETZTES = "letztesDokument"
    }
}
