package de.svenzedder.pdfbetrachter

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Einstellungen: verschiebbare, ein-/ausklappbare Kacheln (Standard eingeklappt),
 * „Alle ein-/ausklappen“ und die Version zentriert in der letzten Zeile.
 */
class EinstellungenActivity : Activity() {

    private val einstellungen by lazy { getSharedPreferences("einstellungen", MODE_PRIVATE) }
    private val ordnerliste by lazy { Ordnerliste(this) }

    private lateinit var liste: LinearLayout
    private lateinit var btnAlle: TextView
    private val kacheln = LinkedHashMap<String, View>()
    private var zugriffText: TextView? = null
    private var ordnerText: TextView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_einstellungen)
        liste = findViewById(R.id.kachelListe)
        btnAlle = findViewById(R.id.btnAlle)
        findViewById<View>(R.id.btnZurueckE).setOnClickListener { finish() }
        btnAlle.setOnClickListener { alleUmschalten() }
        randAbstaende()

        kacheln[ZOOM] = kachel(R.string.k_zoom) { zoomInhalt(it) }
        kacheln[DREH] = kachel(R.string.k_dreh) { drehInhalt(it) }
        kacheln[ORDNER] = kachel(R.string.k_ordner) { ordnerInhalt(it) }
        kacheln[ZUGRIFF] = kachel(R.string.k_zugriff) { zugriffInhalt(it) }

        // Gespeicherte Reihenfolge anwenden, neue Kacheln hinten anhängen.
        val reihenfolge = (einstellungen.getString(KEY_REIHENFOLGE, null)?.split(',') ?: emptyList())
            .filter { it in kacheln } + kacheln.keys
        reihenfolge.distinct().forEach { liste.addView(kacheln[it]) }

        val version = try {
            packageManager.getPackageInfo(packageName, 0).versionName
        } catch (_: PackageManager.NameNotFoundException) { "?" }
        findViewById<TextView>(R.id.versionZeile).text = getString(R.string.version_zeile, version)
        alleKnopfAktualisieren()
    }

    override fun onResume() {
        super.onResume()
        zugriffText?.text = getString(if (hatZugriff()) R.string.k_zugriff_ja else R.string.k_zugriff_nein)
        ordnerTextAktualisieren()
    }

    // ---------------------------------------------------------------- Kacheln

    private fun kachel(titel: Int, fuellen: (LinearLayout) -> Unit): View {
        val v = LayoutInflater.from(this).inflate(R.layout.kachel, liste, false)
        v.findViewById<TextView>(R.id.kachelTitel).setText(titel)
        val inhalt = v.findViewById<LinearLayout>(R.id.kachelInhalt)
        fuellen(inhalt)
        val kopf = v.findViewById<View>(R.id.kachelKopf)
        kopf.setOnClickListener { setzeOffen(v, inhalt.visibility != View.VISIBLE); alleKnopfAktualisieren() }
        verschiebbar(v, kopf)
        return v
    }

    private fun setzeOffen(k: View, offen: Boolean) {
        k.findViewById<View>(R.id.kachelInhalt).visibility = if (offen) View.VISIBLE else View.GONE
        k.findViewById<ImageView>(R.id.kachelDreieck).rotation = if (offen) 90f else 0f
    }

    private fun istOffen(k: View) = k.findViewById<View>(R.id.kachelInhalt).visibility == View.VISIBLE

    private fun alleUmschalten() {
        val alleOffen = kacheln.values.all { istOffen(it) }
        kacheln.values.forEach { setzeOffen(it, !alleOffen) }
        alleKnopfAktualisieren()
    }

    private fun alleKnopfAktualisieren() {
        btnAlle.setText(if (kacheln.values.all { istOffen(it) }) R.string.alle_einklappen else R.string.alle_ausklappen)
    }

    /** Kachel per Gedrückthalten des Kopfes und Ziehen verschieben. */
    private fun verschiebbar(kachel: View, kopf: View) {
        val wartezeit = ViewConfiguration.getLongPressTimeout().toLong()
        val toleranz = ViewConfiguration.get(this).scaledTouchSlop
        var ziehen = false
        var startY = 0f
        var startOben = 0
        val langDruck = Runnable {
            ziehen = true
            kopf.isPressed = false
            kopf.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            kachel.elevation = 12f
            kachel.alpha = 0.92f
            liste.parent.requestDisallowInterceptTouchEvent(true)
        }
        kopf.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    ziehen = false
                    startY = e.rawY
                    startOben = kachel.top
                    kopf.postDelayed(langDruck, wartezeit)
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!ziehen) {
                        if (abs(e.rawY - startY) > toleranz) kopf.removeCallbacks(langDruck)
                        false
                    } else {
                        kachel.translationY = e.rawY - startY + startOben - kachel.top
                        tauschenWennNoetig(kachel)
                        true
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    kopf.removeCallbacks(langDruck)
                    if (ziehen) {
                        ziehen = false
                        kachel.animate().translationY(0f).setDuration(120).start()
                        kachel.elevation = 2f * resources.displayMetrics.density
                        kachel.alpha = 1f
                        reihenfolgeSpeichern()
                        true
                    } else false
                }
                else -> ziehen
            }
        }
    }

    private fun tauschenWennNoetig(kachel: View) {
        if (liste.isLayoutRequested) return // erst neu anordnen lassen, sonst wird mehrfach getauscht
        val i = liste.indexOfChild(kachel)
        val mitte = kachel.top + kachel.translationY + kachel.height / 2f
        val unten = if (i < liste.childCount - 1) liste.getChildAt(i + 1) else null
        val oben = if (i > 0) liste.getChildAt(i - 1) else null
        val ziel = when {
            unten != null && mitte > unten.top + unten.height / 2f -> i + 1
            oben != null && mitte < oben.top + oben.height / 2f -> i - 1
            else -> return
        }
        val finger = kachel.top + kachel.translationY
        liste.removeViewAt(i)
        liste.addView(kachel, ziel)
        // Nach dem Neuanordnen an der Fingerposition halten.
        kachel.post { kachel.translationY = finger - kachel.top }
    }

    private fun reihenfolgeSpeichern() {
        val ids = (0 until liste.childCount).mapNotNull { i -> kacheln.entries.firstOrNull { it.value === liste.getChildAt(i) }?.key }
        einstellungen.edit().putString(KEY_REIHENFOLGE, ids.joinToString(",")).apply()
    }

    // ---------------------------------------------------------------- Inhalte

    private fun text(t: CharSequence) = TextView(this).apply {
        text = t
        setTextColor(getColor(R.color.text_grau))
        textSize = 13f
        setPadding(0, dp(4), 0, dp(4))
    }

    private fun knopf(t: Int, klick: () -> Unit) = Button(this, null, android.R.attr.borderlessButtonStyle).apply {
        setText(t)
        setTextColor(getColor(R.color.primaer))
        isAllCaps = false
        setOnClickListener { klick() }
    }

    private fun knopfZeile(vararg knoepfe: View) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.END
        knoepfe.forEach { addView(it) }
    }

    private fun dp(w: Int) = (w * resources.displayMetrics.density).roundToInt()

    private fun zoomInhalt(c: LinearLayout) {
        val min = ZoomAnsicht.MIN_ZOOM.toInt()
        val max = ZoomAnsicht.MAX_ZOOM.toInt()
        val felder = listOf(KEY_ZOOM_KNOPF1 to 50, KEY_ZOOM_KNOPF2 to 100).mapIndexed { i, (key, std) ->
            c.addView(text(getString(if (i == 0) R.string.k_zoom_links else R.string.k_zoom_rechts)))
            val zeile = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            val feld = EditText(this).apply {
                inputType = InputType.TYPE_CLASS_NUMBER
                setEms(3)
                isSingleLine = true
                importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            }
            val leiste = SeekBar(this).apply { this.max = max - min }
            zeile.addView(feld)
            zeile.addView(TextView(this).apply { text = "%"; setTextColor(getColor(R.color.text)) })
            zeile.addView(leiste, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            c.addView(zeile)
            var intern = false
            leiste.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, w: Int, nutzer: Boolean) {
                    if (!nutzer || intern) return
                    intern = true; feld.setText((w + min).toString()); feld.error = null; intern = false
                }
                override fun onStartTrackingTouch(s: SeekBar) {}
                override fun onStopTrackingTouch(s: SeekBar) {}
            })
            feld.addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(e: Editable?) {
                    if (intern) return
                    val w = e?.toString()?.toIntOrNull() ?: return
                    if (w in min..max) { intern = true; leiste.progress = w - min; intern = false }
                }
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, d: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, d: Int) {}
            })
            Triple(key, std, feld to leiste)
        }
        fun laden() = felder.forEach { (key, std, fl) ->
            val w = einstellungen.getInt(key, std)
            fl.first.setText(w.toString()); fl.second.progress = w - min; fl.first.error = null
        }
        laden()
        c.addView(knopfZeile(
            knopf(R.string.verwerfen) { laden() },
            knopf(R.string.speichern) {
                val werte = felder.map { it.third.first.text.toString().toIntOrNull() }
                var ok = true
                felder.forEachIndexed { i, f ->
                    val w = werte[i]
                    if (w == null || w < min || w > max) { f.third.first.error = getString(R.string.zoom_ungueltig); ok = false }
                }
                if (ok) {
                    val e = einstellungen.edit()
                    felder.forEachIndexed { i, f -> e.putInt(f.first, werte[i]!!) }
                    e.apply()
                    Toast.makeText(this, R.string.k_gespeichert, Toast.LENGTH_SHORT).show()
                }
            }
        ))
    }

    private fun drehInhalt(c: LinearLayout) {
        c.addView(text(getString(R.string.k_dreh_text)))
        c.addView(knopfZeile(knopf(R.string.k_dreh_zuruecksetzen) {
            einstellungen.edit().remove(KEY_LEISTE_X).remove(KEY_LEISTE_Y).apply()
            Toast.makeText(this, R.string.k_dreh_zurueckgesetzt, Toast.LENGTH_SHORT).show()
        }))
    }

    private fun ordnerInhalt(c: LinearLayout) {
        ordnerText = text("").also { c.addView(it) }
        ordnerTextAktualisieren()
        c.addView(knopfZeile(
            knopf(R.string.k_favoriten_leeren) { leerenFragen(R.string.ordner_favoriten) { ordnerliste.favoritenLeeren() } },
            knopf(R.string.k_letzte_leeren) { leerenFragen(R.string.ordner_letzte) { ordnerliste.letzteLeeren() } }
        ))
    }

    private fun ordnerTextAktualisieren() {
        ordnerText?.text = getString(R.string.k_ordner_text, ordnerliste.favoriten().size, ordnerliste.letzte().size)
    }

    private fun leerenFragen(name: Int, aktion: () -> Unit) {
        AlertDialog.Builder(this)
            .setMessage(getString(R.string.k_leeren_frage, getString(name)))
            .setPositiveButton(R.string.k_leeren) { _, _ -> aktion(); ordnerTextAktualisieren() }
            .setNegativeButton(R.string.abbrechen, null)
            .show()
    }

    private fun zugriffInhalt(c: LinearLayout) {
        zugriffText = text("").also { c.addView(it) }
        c.addView(text(getString(R.string.k_zugriff_text)))
        c.addView(knopfZeile(knopf(R.string.k_zugriff_oeffnen) {
            try {
                if (Build.VERSION.SDK_INT >= 30) {
                    startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
                } else {
                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                }
            } catch (_: Exception) {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            }
        }))
    }

    private fun hatZugriff(): Boolean =
        if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    private fun randAbstaende() {
        val kopf = findViewById<View>(R.id.eKopf)
        val fuss = findViewById<View>(R.id.versionZeile)
        val kopfOben = kopf.paddingTop
        val fussUnten = fuss.paddingBottom
        findViewById<View>(R.id.eWurzel).setOnApplyWindowInsetsListener { v, insets ->
            var oben = 0; var unten = 0; var links = 0; var rechts = 0
            if (Build.VERSION.SDK_INT >= 30) {
                val i = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                oben = i.top; unten = i.bottom; links = i.left; rechts = i.right
            } else {
                @Suppress("DEPRECATION")
                run { oben = insets.systemWindowInsetTop; unten = insets.systemWindowInsetBottom; links = insets.systemWindowInsetLeft; rechts = insets.systemWindowInsetRight }
            }
            kopf.setPadding(kopf.paddingLeft, kopfOben + oben, kopf.paddingRight, kopf.paddingBottom)
            fuss.setPadding(fuss.paddingLeft, fuss.paddingTop, fuss.paddingRight, fussUnten + unten)
            v.setPadding(links, 0, rechts, 0)
            insets
        }
    }

    companion object {
        private const val ZOOM = "zoom"
        private const val DREH = "dreh"
        private const val ORDNER = "ordner"
        private const val ZUGRIFF = "zugriff"
        private const val KEY_REIHENFOLGE = "kachelReihenfolge"
        // Gemeinsame Schlüssel mit MainActivity
        const val KEY_ZOOM_KNOPF1 = "zoomKnopf1"
        const val KEY_ZOOM_KNOPF2 = "zoomKnopf2"
        const val KEY_LEISTE_X = "drehLeisteX"
        const val KEY_LEISTE_Y = "drehLeisteY"
    }
}
