package app.atomic

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.provider.MediaStore

// Atomic — benchmark export to the shared Downloads folder.
//
// The export used to land in the app's private filesDir/benchmarks/,
// which no file manager can see; the button then claimed "Saved to
// benchmarks/..." for a folder Robert cannot open. On Android 10+
// the JSON now goes to Downloads/benchmarks through MediaStore (no
// permission needed for the app's own files). Older Android has no
// shared Downloads store, and the app deliberately declares no
// storage permission, so there the export falls back to the private
// directory — and the notice says so. The returned outcome always
// names the true location; the caller shows noticeText() verbatim.
// SPDX-License-Identifier: GPL-3.0-or-later

/**
 * Exports the last benchmark capture as JSON. Android 10+ writes
 * to Downloads/benchmarks via MediaStore; older Android (and any
 * MediaStore failure) falls back to the app's private
 * filesDir/benchmarks/. Returns where the file really landed.
 */
fun exportBenchmark(context: Context, chain: String): ExportOutcome {
    val json = Benchmark.exportJson(chain) ?: return ExportOutcome.Failed
    // The name is generated once and used for both paths, so the
    // fallback file never carries a different timestamp than the
    // attempted Downloads name (audit S8/F11 cosmetic note).
    val name = Benchmark.exportFileName()
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        writeToDownloads(context, json, name)?.let { return it }
    }
    val file = Benchmark.exportResult(context.filesDir, chain, name)
    return if (file != null) ExportOutcome.Private(file.name) else ExportOutcome.Failed
}

/**
 * Inserts the JSON into MediaStore Downloads under
 * Download/benchmarks. Returns null (leaving no partial entry
 * behind) when the insert or the write fails. The insert and the
 * open are wrapped in runCatching (audit S8/F11): a throwing
 * MediaStore used to propagate out of the Export button's onClick
 * and crash the app instead of falling back to the private
 * directory.
 */
private fun writeToDownloads(context: Context, json: String, name: String): ExportOutcome? {
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, name)
        put(MediaStore.MediaColumns.MIME_TYPE, Benchmark.EXPORT_MIME_TYPE)
        put(MediaStore.MediaColumns.RELATIVE_PATH, Benchmark.EXPORT_RELATIVE_PATH)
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
        stream.use { it.write(json.toByteArray(Charsets.UTF_8)) }
    } catch (_: Exception) {
        runCatching { context.contentResolver.delete(uri, null, null) }
        return null
    }
    return ExportOutcome.Downloads(name)
}
