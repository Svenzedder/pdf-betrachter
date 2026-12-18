package de.svenzedder.pdfbetrachter

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document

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
