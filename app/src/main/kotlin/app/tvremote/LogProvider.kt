package app.tvremote

import android.content.ClipData
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Lets the app that the log is shared with read that one file, and nothing else. */
class LogProvider : ContentProvider() {
    override fun onCreate() = true

    private fun file(uri: Uri): File =
        File(folder(context!!), uri.lastPathSegment ?: "").takeIf { NAME.matches(it.name) && it.isFile } ?: throw FileNotFoundException()

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException("for reading only")
        return ParcelFileDescriptor.open(file(uri), ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun query(uri: Uri, columns: Array<String>?, where: String?, args: Array<String>?, order: String?): Cursor {
        val file = file(uri)
        val names = columns ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return MatrixCursor(names).apply {
            addRow(names.map { when (it) { OpenableColumns.DISPLAY_NAME -> file.name; OpenableColumns.SIZE -> file.length(); else -> null } })
        }
    }

    override fun getType(uri: Uri) = "text/plain"
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun update(uri: Uri, values: ContentValues?, where: String?, args: Array<String>?) = 0
    override fun delete(uri: Uri, where: String?, args: Array<String>?) = 0

    companion object {
        private val NAME = Regex("tv-remote-log_[A-Za-z0-9-]+_[0-9-]+_[0-9-]+\\.txt")
        private fun folder(context: Context) = File(context.cacheDir, "sent-log")

        /** Puts the whole log into one text file. Takes a moment: not for the main thread. */
        fun build(app: RemoteApp): File {
            val folder = folder(app).apply { deleteRecursively(); mkdirs() }
            val model = Build.MODEL.replace(Regex("[^A-Za-z0-9]+"), "-").trim('-').ifEmpty { "device" }
            val now = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss", Locale.ROOT))
            return File(folder, "tv-remote-log_${model}_$now.txt").also { app.journal.exportTo(it, "TV Remote, the log of this device") }
        }

        fun share(context: Context, file: File): Intent {
            val uri = Uri.Builder().scheme("content").authority(context.packageName + ".log").appendPath(file.name).build()
            val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, uri)
                .putExtra(Intent.EXTRA_SUBJECT, file.name).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            send.clipData = ClipData.newRawUri(file.name, uri)
            return Intent.createChooser(send, "Send the log")
        }
    }
}
