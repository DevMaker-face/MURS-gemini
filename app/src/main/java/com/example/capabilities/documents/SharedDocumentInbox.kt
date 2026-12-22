package com.example.capabilities.documents

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicInteger

private const val TAG = "SharedDocumentInbox"
private const val MAX_PENDING_ITEMS = 12

/**
 * Buzón en memoria para documentos compartidos hacia MUR (Sharesheet, Abrir con, selector SAF).
 * GARANTÍA DE PRIVACIDAD: esta clase JAMÁS llama a `contentResolver.openInputStream(uri)`.
 * Solo inspecciona metadatos seguros (`DISPLAY_NAME`, `SIZE`, `MIME_TYPE` y pistas del Intent).
 */
object SharedDocumentInbox {

    private val seq = AtomicInteger(1)

    private val _pending = MutableStateFlow<List<PendingSharedDocument>>(emptyList())
    val pending: StateFlow<List<PendingSharedDocument>> = _pending.asStateFlow()

    /**
     * Procesa un Intent entrante de compartir/abrir. Devuelve `true` si contenía
     * al menos un URI de documento válido y seguro.
     */
    fun enqueueFromIntent(
        context: Context,
        intent: Intent,
        referrerUri: Uri? = null,
    ): Boolean {
        val action = intent.action ?: return false
        val uris = extractUris(intent)
        if (uris.isEmpty()) return false

        val sourcePkg = resolveSourcePackage(context, referrerUri)
        val sourceApp = friendlySourceApp(context, sourcePkg)
        val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT).orEmpty()
            .ifBlank { intent.getStringExtra(Intent.EXTRA_TITLE).orEmpty() }
            .take(140)
        val extraText = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty().take(300)
        val emails = intent.getStringArrayExtra(Intent.EXTRA_EMAIL)?.toList().orEmpty()
        val senderHint = DocumentAccessEngine.inferSenderHint(
            subject = subject,
            extraText = extraText,
            emails = emails,
            sourceApp = sourceApp,
        )

        var added = 0
        for (uri in uris.take(5)) {
            if (!isSafeExternalUri(context, uri)) {
                Log.w(TAG, "Rejected unsafe URI scheme or internal path: ${uri.scheme}")
                continue
            }
            val meta = querySafeMetadata(context, uri, intent.type)
            val doc = PendingSharedDocument(
                id = "doc_${System.currentTimeMillis().toString(36)}_${seq.getAndIncrement()}",
                uriString = uri.toString(),
                displayName = meta.displayName,
                mimeType = meta.mimeType,
                sizeBytes = meta.sizeBytes,
                sourceApp = sourceApp,
                sourcePackage = sourcePkg,
                senderHint = senderHint,
                subjectHint = subject,
            )
            addPending(doc)
            added++
        }
        return added > 0
    }

    /**
     * Agrega un documento elegido manualmente por la persona con el selector cero-permisos (SAF).
     */
    fun enqueueFromPicker(
        context: Context,
        uri: Uri,
        sourceLabel: String = "Selector",
    ): PendingSharedDocument? {
        if (!isSafeExternalUri(context, uri)) return null
        // Intenta mantener permiso de lectura solo si el proveedor lo ofrece; no lee ningún byte.
        runCatching {
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        }
        val meta = querySafeMetadata(context, uri, null)
        val doc = PendingSharedDocument(
            id = "doc_${System.currentTimeMillis().toString(36)}_${seq.getAndIncrement()}",
            uriString = uri.toString(),
            displayName = meta.displayName,
            mimeType = meta.mimeType,
            sizeBytes = meta.sizeBytes,
            sourceApp = sourceLabel,
            sourcePackage = "",
            senderHint = "",
        )
        addPending(doc)
        return doc
    }

    fun remove(docId: String) {
        _pending.update { list -> list.filterNot { it.id == docId } }
    }

    fun clearAll() {
        _pending.value = emptyList()
    }

    private fun addPending(doc: PendingSharedDocument) {
        _pending.update { current ->
            val dedup = current.filterNot { it.uriString == doc.uriString }
            (listOf(doc) + dedup).take(MAX_PENDING_ITEMS)
        }
    }

    private fun extractUris(intent: Intent): List<Uri> {
        val result = mutableListOf<Uri>()
        when (intent.action) {
            Intent.ACTION_SEND -> {
                val stream = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_STREAM)
                }
                if (stream != null) result += stream
                else intent.clipData?.let { clip ->
                    for (i in 0 until clip.itemCount) {
                        clip.getItemAt(i).uri?.let { result += it }
                    }
                }
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val streams = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
                }
                if (!streams.isNullOrEmpty()) {
                    result += streams
                } else {
                    intent.clipData?.let { clip ->
                        for (i in 0 until clip.itemCount) {
                            clip.getItemAt(i).uri?.let { result += it }
                        }
                    }
                }
            }
            Intent.ACTION_VIEW -> {
                intent.data?.let { result += it }
            }
        }
        return result.distinct()
    }

    /**
     * Protege contra ataques de tipo confused-deputy: solo acepta `content://` (excluyendo el propio
     * FileProvider/paquete interno de MUR).
     */
    internal fun isSafeExternalUri(context: Context, uri: Uri): Boolean {
        val scheme = uri.scheme?.lowercase().orEmpty()
        if (scheme != "content") return false
        val authority = uri.authority?.lowercase().orEmpty()
        if (authority.isBlank()) return false
        val myPkg = context.packageName.lowercase()
        if (authority == "$myPkg.fileprovider" || authority.startsWith("$myPkg.")) {
            return false
        }
        return true
    }

    private data class SafeDocMeta(
        val displayName: String,
        val mimeType: String,
        val sizeBytes: Long,
    )

    private fun querySafeMetadata(context: Context, uri: Uri, fallbackMime: String?): SafeDocMeta {
        var name = ""
        var size = -1L
        runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameIdx >= 0 && !cursor.isNull(nameIdx)) {
                        name = cursor.getString(nameIdx).orEmpty()
                    }
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                        size = cursor.getLong(sizeIdx)
                    }
                }
            }
        }
        val cleanName = name
            .replace(Regex("[\\r\\n/\\\\]"), "_")
            .trim()
            .take(120)
            .ifBlank { uri.lastPathSegment?.substringAfterLast('/')?.take(80).orEmpty() }
            .ifBlank { "Documento compartido" }
        val resolvedMime = runCatching { context.contentResolver.getType(uri) }
            .getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?: fallbackMime?.takeIf { it.isNotBlank() && it != "*/*" }
            ?: inferMimeFromName(cleanName)
        return SafeDocMeta(
            displayName = cleanName,
            mimeType = resolvedMime,
            sizeBytes = size,
        )
    }

    private fun inferMimeFromName(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "pdf" -> "application/pdf"
        "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        "doc" -> "application/msword"
        "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        "xls" -> "application/vnd.ms-excel"
        "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
        "csv" -> "text/csv"
        "md" -> "text/markdown"
        "json" -> "application/json"
        "xml" -> "application/xml"
        "html", "htm" -> "text/html"
        "txt" -> "text/plain"
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "webp" -> "image/webp"
        else -> "application/octet-stream"
    }

    private fun resolveSourcePackage(context: Context, referrerUri: Uri?): String {
        val raw = referrerUri?.takeIf { it.scheme == "android-app" }?.host.orEmpty()
        return if (raw.equals(context.packageName, ignoreCase = true)) "" else raw
    }

    private fun friendlySourceApp(context: Context, pkg: String): String {
        if (pkg.isBlank()) return "Compartido"
        return when (pkg) {
            "com.google.android.gm" -> "Gmail"
            "com.microsoft.office.outlook" -> "Outlook"
            "com.yahoo.mobile.client.android.mail" -> "Yahoo Mail"
            "com.whatsapp" -> "WhatsApp"
            "com.whatsapp.w4b" -> "WhatsApp Business"
            "org.telegram.messenger" -> "Telegram"
            "com.android.chrome" -> "Chrome"
            "org.mozilla.firefox" -> "Firefox"
            "com.google.android.apps.docs" -> "Google Drive"
            "com.google.android.documentsui", "com.android.documentsui" -> "Descargas"
            "com.google.android.apps.nbu.files" -> "Files"
            else -> runCatching {
                val pm = context.packageManager
                val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0))
                } else {
                    @Suppress("DEPRECATION")
                    pm.getApplicationInfo(pkg, 0)
                }
                pm.getApplicationLabel(info).toString().take(36)
            }.getOrDefault(pkg.substringAfterLast('.').replaceFirstChar { it.uppercase() })
        }
    }
}
