package de.svenzedder.pdfbetrachter

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/** Ein Ordner bei einem Dokumentanbieter (Speicher, SD-Karte, Cloud …). */
data class Ordner(
    val authority: String,
    val dokumentId: String,
    val name: String,
    val pfad: String
) {
    val schluessel: String get() = "$authority|$dokumentId"

    fun alsJson(): JSONObject = JSONObject()
        .put("a", authority).put("d", dokumentId).put("n", name).put("p", pfad)

    companion object {
        fun ausJson(o: JSONObject) = Ordner(o.getString("a"), o.getString("d"), o.optString("n"), o.optString("p"))
    }
}

/**
 * Zuletzt genutzte Ordner und Favoriten.
 * Angezeigt werden alle Favoriten und dazu die letzten Ordner:
 * 10 minus Anzahl Favoriten, aber mindestens 3.
 */
class Ordnerliste(context: Context) {

    private val prefs: SharedPreferences = context.getSharedPreferences("ordner", Context.MODE_PRIVATE)

    fun favoriten(): List<Ordner> = lesen(KEY_FAVORITEN)

    /** Zuletzt genutzte Ordner ohne Favoriten, in der anzuzeigenden Anzahl. */
    fun letzte(): List<Ordner> {
        val fav = favoriten().map { it.schluessel }.toSet()
        val anzahl = maxOf(MIN_LETZTE, MAX_GESAMT - fav.size)
        return lesen(KEY_LETZTE).filter { it.schluessel !in fav }.take(anzahl)
    }

    fun favoritenLeeren() = prefs.edit().remove(KEY_FAVORITEN).apply()

    fun letzteLeeren() = prefs.edit().remove(KEY_LETZTE).apply()

    fun istFavorit(o: Ordner) = favoriten().any { it.schluessel == o.schluessel }

    /** Ordner als zuletzt genutzt merken (an erster Stelle). */
    fun merken(o: Ordner) {
        val liste = lesen(KEY_LETZTE).filter { it.schluessel != o.schluessel }.toMutableList()
        liste.add(0, o)
        schreiben(KEY_LETZTE, liste.take(SPEICHER_LETZTE))
    }

    /** Favorit setzen oder entfernen. Ein entfernter Favorit bleibt bei den letzten Ordnern. */
    fun favoritUmschalten(o: Ordner) {
        val fav = favoriten().toMutableList()
        if (fav.removeAll { it.schluessel == o.schluessel }) {
            val letzte = lesen(KEY_LETZTE)
            if (letzte.none { it.schluessel == o.schluessel }) {
                schreiben(KEY_LETZTE, (listOf(o) + letzte).take(SPEICHER_LETZTE))
            }
        } else {
            fav.add(o)
        }
        schreiben(KEY_FAVORITEN, fav)
    }

    private fun lesen(key: String): List<Ordner> {
        val text = prefs.getString(key, null) ?: return emptyList()
        return try {
            val a = JSONArray(text)
            (0 until a.length()).map { Ordner.ausJson(a.getJSONObject(it)) }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun schreiben(key: String, liste: List<Ordner>) {
        val a = JSONArray()
        liste.forEach { a.put(it.alsJson()) }
        prefs.edit().putString(key, a.toString()).apply()
    }

    companion object {
        private const val KEY_LETZTE = "letzte"
        private const val KEY_FAVORITEN = "favoriten"
        private const val MAX_GESAMT = 10
        private const val MIN_LETZTE = 3
        /** Es werden mehr gespeichert als angezeigt, damit nach dem Entfernen von Favoriten genug übrig sind. */
        private const val SPEICHER_LETZTE = 30
    }
}
