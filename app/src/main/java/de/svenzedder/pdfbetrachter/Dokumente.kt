package de.svenzedder.pdfbetrachter

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.OpenableColumns
import android.os.Environment
import java.io.File

/** Hilfsfunktionen rund um das Storage Access Framework. */
object Dokumente {

    const val EXTERNER_SPEICHER = "com.android.externalstorage.documents"

    data class Eintrag(val id: String, val name: String, val istOrdner: Boolean)

    /** Persistierte Ordnerfreigabe, die den Ordner abdeckt – oder null. */
    fun freigabeFuer(context: Context, o: Ordner): Uri? =
        context.contentResolver.persistedUriPermissions
            .filter { it.isReadPermission && DocumentsContract.isTreeUri(it.uri) && it.uri.authority == o.authority }
            .map { it.uri }
            .firstOrNull { deckt(DocumentsContract.getTreeDocumentId(it), o.dokumentId) }

    private fun deckt(baumId: String, id: String): Boolean =
        id == baumId || id.startsWith("$baumId/") || (baumId.endsWith(":") && id.startsWith(baumId))

    /** Unterordner und PDFs eines Ordners, Ordner zuerst, alphabetisch. */
    fun inhalt(cr: ContentResolver, baum: Uri, ordnerId: String): List<Eintrag> {
        val kinder = DocumentsContract.buildChildDocumentsUriUsingTree(baum, ordnerId)
        val liste = ArrayList<Eintrag>()
        cr.query(kinder, arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE), null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0) ?: continue
                val name = c.getString(1) ?: id
                val mime = c.getString(2) ?: ""
                if (name.startsWith(".")) continue
                val ordner = mime == Document.MIME_TYPE_DIR
                if (ordner || mime == "application/pdf" || name.endsWith(".pdf", ignoreCase = true)) {
                    liste.add(Eintrag(id, name, ordner))
                }
            }
        }
        return liste.sortedWith(compareBy<Eintrag>({ !it.istOrdner }, { it.name.lowercase() }))
    }

    fun ordnerAusBaum(cr: ContentResolver, baum: Uri, id: String = DocumentsContract.getTreeDocumentId(baum)): Ordner {
        val name = anzeigeName(cr, DocumentsContract.buildDocumentUriUsingTree(baum, id)) ?: id.substringAfterLast('/').substringAfter(':')
        return Ordner(baum.authority ?: "", id, name, pfadAusId(id, name))
    }

    /** Übergeordneter Ordner einer Datei, soweit der Anbieter das hergibt (interner Speicher, SD-Karte). */
    fun elternOrdner(uri: Uri): Ordner? {
        if (uri.authority != EXTERNER_SPEICHER) return null
        val id = try { DocumentsContract.getDocumentId(uri) } catch (_: Exception) { return null }
        if (!id.contains('/')) return null
        val eltern = id.substringBeforeLast('/')
        val name = eltern.substringAfterLast('/').substringAfter(':').ifEmpty { "Speicher" }
        return Ordner(EXTERNER_SPEICHER, eltern, name, pfadAusId(eltern, name))
    }

    private fun pfadAusId(id: String, name: String): String =
        if (id.contains(':')) id.substringAfter(':').ifEmpty { name } else name

    fun anzeigeName(cr: ContentResolver, uri: Uri): String? = try {
        cr.query(uri, arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    } catch (_: Exception) {
        null
    }

    /** true, wenn der Anbieter das Löschen erlaubt; null, wenn unbekannt. */
    fun darfLoeschen(context: Context, uri: Uri): Boolean? {
        if (!DocumentsContract.isDocumentUri(context, uri)) return false
        return try {
            context.contentResolver.query(uri, arrayOf(Document.COLUMN_FLAGS), null, null, null)?.use { c ->
                if (c.moveToFirst()) (c.getInt(0) and Document.FLAG_SUPPORTS_DELETE) != 0 else null
            }
        } catch (_: Exception) {
            null
        }
    }

    /** Löscht mit mehreren Versuchen, damit eine eben gelöste Sperre sicher aufgehoben ist. */
    fun loeschenMitWarten(cr: ContentResolver, uri: Uri): Boolean {
        repeat(6) {
            Thread.sleep(300)
            try {
                if (DocumentsContract.deleteDocument(cr, uri)) return true
            } catch (_: Exception) {
            }
        }
        return false
    }

    /** Dateigröße laut Anbieter, -1 wenn unbekannt. */
    fun groesse(cr: ContentResolver, uri: Uri): Long = try {
        cr.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else -1L
        } ?: -1L
    } catch (_: Exception) {
        -1L
    }

    /**
     * Versucht, den echten Speicherort einer übergebenen Datei zu ermitteln
     * (interner Speicher, SD-Karte). Cloud-Dateien und Mail-Anhänge haben keinen – dann null.
     */
    fun echterPfad(context: Context, uri: Uri): String? {
        if (uri.scheme == "file") return uri.path
        if (uri.scheme != "content") return null
        val kandidaten = ArrayList<String>()
        // 1. Dokument-ID des Speicheranbieters, z. B. "primary:Download/a.pdf" oder "1A2B-3C4D:Scans/a.pdf"
        try {
            if (DocumentsContract.isDocumentUri(context, uri)) {
                val id = DocumentsContract.getDocumentId(uri)
                when {
                    id.startsWith("raw:") -> kandidaten.add(id.removePrefix("raw:"))
                    uri.authority == EXTERNER_SPEICHER && id.contains(':') -> {
                        val vol = id.substringBefore(':')
                        val rest = id.substringAfter(':')
                        val basis = if (vol.equals("primary", true)) Environment.getExternalStorageDirectory().path else "/storage/$vol"
                        kandidaten.add("$basis/$rest")
                    }
                }
            }
        } catch (_: Exception) {
        }
        // 2. Spalte "_data" (MediaStore und viele Dateimanager)
        try {
            context.contentResolver.query(uri, arrayOf("_data"), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0)?.let { kandidaten.add(it) }
            }
        } catch (_: Exception) {
        }
        // 3. Pfad steckt in der Adresse, z. B. content://dateimanager/root/storage/emulated/0/Download/a.pdf
        val pfad = Uri.decode(uri.encodedPath ?: "")
        listOf("/storage/", "/sdcard/", "/mnt/").forEach { m ->
            val i = pfad.indexOf(m)
            if (i >= 0) kandidaten.add(pfad.substring(i))
        }
        val name = anzeigeName(context.contentResolver, uri)
            ?: try { context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null } } catch (_: Exception) { null }
        return kandidaten
            .map { it.replace("/sdcard/", Environment.getExternalStorageDirectory().path + "/") }
            .firstOrNull { k -> k.startsWith("/") && (name == null || File(k).name == name) }
    }

    /** Ordner (für die Liste der letzten Ordner) aus einem Dateipfad im Speicher. */
    fun ordnerAusPfad(pfad: String): Ordner? {
        val basis = Environment.getExternalStorageDirectory().path
        val ordner = File(pfad).parent ?: return null
        val (vol, rest) = when {
            ordner == basis -> "primary" to ""
            ordner.startsWith("$basis/") -> "primary" to ordner.removePrefix("$basis/")
            ordner.startsWith("/storage/") -> {
                val teile = ordner.removePrefix("/storage/").split('/', limit = 2)
                teile[0] to (teile.getOrNull(1) ?: "")
            }
            else -> return null
        }
        val name = if (rest.isEmpty()) "Speicher" else rest.substringAfterLast('/')
        return Ordner(EXTERNER_SPEICHER, "$vol:$rest", name, rest.ifEmpty { name })
    }

    /** Löscht über den Dateipfad (wie ein Dateimanager), mit Prüfung von Name und Größe. */
    fun pfadLoeschenMitWarten(pfad: String, groesse: Long): Boolean {
        val datei = File(pfad)
        repeat(6) {
            Thread.sleep(300)
            if (!datei.exists()) return false
            if (groesse >= 0 && datei.length() != groesse) return false
            if (datei.delete()) return true
        }
        return false
    }

    fun ordnerAuswahlIntent(start: Ordner?): Intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
        addFlags(
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
        )
        if (start != null) {
            putExtra(DocumentsContract.EXTRA_INITIAL_URI, DocumentsContract.buildDocumentUri(start.authority, start.dokumentId))
        }
    }

    fun freigabeUebernehmen(context: Context, uri: Uri) {
        try {
            context.contentResolver.takePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        } catch (_: SecurityException) {
            try {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: SecurityException) {
            }
        }
    }
}
