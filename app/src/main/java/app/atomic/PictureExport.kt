package app.atomic

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// Atomic — picture-problem export to the shared Downloads folder.
//
// The single shared export for the recorded picture report:
// the pause menu's "Report picture problem" (GameScreen.kt)
// records the bundle and exports it in the same tap, and the
// "Picture problem report" section in Settings (Settings.kt)
// re-exports the last recorded bundle. Both call this one
// function and show its outcome verbatim, so the two can never
// disagree about where the files landed.
//
// Mirrors GlFailureExport.kt exactly in shape: on Android 10+
// the files go to Downloads/picture-report through MediaStore
// (no permission needed for the app's own files). Older Android
// has no shared Downloads store, and the app deliberately
// declares no storage permission, so there the export falls
// back to the private directory — and the notice says so. The
// three files share one timestamp stamp, generated once and
// used for every path, so the fallback files never carry a
// different timestamp than the attempted Downloads names (same
// rule as the benchmark export). The returned outcome always
// names the true location; the caller shows
// PictureReport.pictureExportNoticeText() verbatim.
// SPDX-License-Identifier: GPL-3.0-or-later

/**
 * Exports the recorded picture-problem bundle (report text +
 * frame PNG + 1x PNG when one was captured). Android 10+
 * writes to Downloads/picture-report via MediaStore; older
 * Android (and any MediaStore failure) falls back to the app's
 * private filesDir/picture-report/. Returns where the files
 * really landed.
 */
fun exportPictureReport(context: Context, bundle: PictureReportBundle): ExportOutcome {
    val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
    val textName = PictureReport.exportFileName(stamp)
    val frameName = PictureReport.exportFrameFileName(stamp)
    val oneXName = PictureReport.exportOneXFileName(stamp)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        writePictureToDownloads(context, bundle, textName, frameName, oneXName)?.let { return it }
    }
    val dir = File(context.filesDir, PictureReport.EXPORT_SUBFOLDER).apply { mkdirs() }
    val textOk = writeFileAtomically(File(dir, textName), bundle.text.toByteArray(Charsets.UTF_8))
    val frameOk = writeFileAtomically(File(dir, frameName), bundle.framePng)
    val oneXOk = bundle.oneXPng?.let { writeFileAtomically(File(dir, oneXName), it) } ?: true
    return if (textOk && frameOk && oneXOk) {
        ExportOutcome.Private(textName)
    } else {
        ExportOutcome.Failed
    }
}

/**
 * Inserts the bundle's files into MediaStore Downloads under
 * Download/picture-report. Returns null (leaving no partial
 * entries behind) when any insert or write fails. The insert
 * and the open are wrapped in runCatching (same shape as the
 * failure export): a throwing MediaStore used to propagate
 * out of an Export button's onClick and crash the app instead
 * of falling back to the private directory.
 */
private fun writePictureToDownloads(
    context: Context,
    bundle: PictureReportBundle,
    textName: String,
    frameName: String,
    oneXName: String,
): ExportOutcome? {
    val inserted = mutableListOf<Uri>()
    fun put(name: String, mime: String, bytes: ByteArray): Boolean {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, PictureReport.EXPORT_RELATIVE_PATH)
        }
        val uri = runCatching {
            context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
        }.getOrNull() ?: return false
        val stream = runCatching {
            context.contentResolver.openOutputStream(uri)
        }.getOrNull()
        if (stream == null) {
            runCatching { context.contentResolver.delete(uri, null, null) }
            return false
        }
        return try {
            stream.use { it.write(bytes) }
            inserted += uri
            true
        } catch (_: Exception) {
            runCatching { context.contentResolver.delete(uri, null, null) }
            false
        }
    }
    val ok = put(textName, PictureReport.EXPORT_MIME_TYPE, bundle.text.toByteArray(Charsets.UTF_8)) &&
        put(frameName, PictureReport.FRAME_MIME_TYPE, bundle.framePng) &&
        (bundle.oneXPng == null || put(oneXName, PictureReport.FRAME_MIME_TYPE, bundle.oneXPng))
    if (!ok) {
        for (uri in inserted) {
            runCatching { context.contentResolver.delete(uri, null, null) }
        }
        return null
    }
    return ExportOutcome.Downloads(textName)
}
