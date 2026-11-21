package app.atomic

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.provider.MediaStore
import java.io.File

// Atomic — graphics-failure export to the shared Downloads folder.
//
// The single shared export used by BOTH access points to the
// recorded failure: the "Export failure report" button on the
// player error screen (GameScreen.kt) and the "Graphics failure
// report" section in Settings (Settings.kt). Both call this one
// function and show its outcome verbatim, so the two can never
// disagree about where the file landed.
//
// Mirrors BenchmarkExport.kt exactly in shape: on Android 10+
// the text goes to Downloads/gl-failure through MediaStore (no
// permission needed for the app's own files). Older Android has
// no shared Downloads store, and the app deliberately declares
// no storage permission, so there the export falls back to the
// private directory — and the notice says so. The returned
// outcome always names the true location; the caller shows
// GlFailureReport.glFailureExportNoticeText() verbatim.
// SPDX-License-Identifier: GPL-3.0-or-later

/**
 * Exports the recorded graphics-failure report as text.
 * Android 10+ writes to Downloads/gl-failure via MediaStore;
 * older Android (and any MediaStore failure) falls back to the
 * app's private filesDir/gl-failure/. Returns where the file
 * really landed.
 */
fun exportGlFailureReport(context: Context, text: String): ExportOutcome {
    // The name is generated once and used for both paths, so the
    // fallback file never carries a different timestamp than the
    // attempted Downloads name (same rule as the benchmark
    // export).
    val name = GlFailureReport.exportFileName()
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        writeGlFailureToDownloads(context, text, name)?.let { return it }
    }
    val dir = File(context.filesDir, GlFailureReport.EXPORT_SUBFOLDER).apply { mkdirs() }
    val file = File(dir, name)
    return if (writeFileAtomically(file, text.toByteArray(Charsets.UTF_8))) {
        ExportOutcome.Private(file.name)
    } else {
        ExportOutcome.Failed
    }
}

/**
 * Inserts the text into MediaStore Downloads under
 * Download/gl-failure. Returns null (leaving no partial entry
 * behind) when the insert or the write fails. The insert and the
 * open are wrapped in runCatching (same shape as the benchmark
 * export): a throwing MediaStore used to propagate out of an
 * Export button's onClick and crash the app instead of falling
 * back to the private directory.
 */
private fun writeGlFailureToDownloads(context: Context, text: String, name: String): ExportOutcome? {
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, name)
        put(MediaStore.MediaColumns.MIME_TYPE, GlFailureReport.EXPORT_MIME_TYPE)
        put(MediaStore.MediaColumns.RELATIVE_PATH, GlFailureReport.EXPORT_RELATIVE_PATH)
    }
    val uri = runCatching {
        context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
    }.getOrNull() ?: return null
    val stream = runCatching {
        context.contentResolver.openOutputStream(uri)
    }.getOrNull()
    if (stream == null) {
        runCatching { context.contentResolver.delete(uri, null, null) }
        return null
    }
    try {
        stream.use { it.write(text.toByteArray(Charsets.UTF_8)) }
    } catch (_: Exception) {
        runCatching { context.contentResolver.delete(uri, null, null) }
        return null
    }
    return ExportOutcome.Downloads(name)
}
