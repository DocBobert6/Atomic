package app.atomic

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.Surface
import java.io.ByteArrayOutputStream
import kotlin.concurrent.thread

// Atomic — picture-problem capture (alpha.67).
//
// Why PixelCopy, not glReadPixels: the GL view renders on
// demand (RENDERMODE_WHEN_DIRTY), so when the game is paused
// no draw runs — and a fresh draw cannot reproduce the paused
// frame anyway (the layer chain's inputs are the session's
// double-buffered frame data, consumed on arrival). PixelCopy
// reads the surface exactly as presented, with no redraw and
// no GL-thread work: the paused frame is the captured frame.
// The capture is one tap in the pause menu: the copy runs
// async, the PNG encode + record + export run off the main
// thread, and the notice arrives through onDone on the main
// thread. Nothing is uploaded, no account, no background
// sending — the bundle waits in Downloads for Robert to send
// it in chat, exactly like a benchmark or failure export.
// SPDX-License-Identifier: GPL-3.0-or-later

/** The metadata for a picture report that the caller knows (GameScreen). */
data class PictureReportMetadata(
    val gameTitle: String,
    val gameSha: String,
    val chainLabel: String,
    val colourProfile: String,
    val dedup: Boolean,
    val resolution: String,
)

/**
 * Captures the picture-problem bundle from the GL surface and
 * exports it. [oneXFrame] is the caller's copy of the session's
 * 1x composited frame (copied on the main thread at tap time,
 * so the session cannot overwrite it mid-capture); null when
 * no frame had been delivered yet — the bundle then carries
 * the frame PNG only. [onDone] always runs on the main thread
 * with the notice to show: the true export location, or an
 * honest failure ("Picture capture failed" / "No picture to
 * capture yet"). Never throws.
 */
fun requestPictureReport(
    context: Context,
    surface: Surface,
    width: Int,
    height: Int,
    oneXFrame: Bitmap?,
    metadata: PictureReportMetadata,
    onDone: (String) -> Unit,
) {
    if (width <= 0 || height <= 0) {
        oneXFrame?.recycle()
        onDone("No picture to capture yet")
        return
    }
    val bitmap = runCatching {
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    }.getOrNull()
    if (bitmap == null) {
        oneXFrame?.recycle()
        onDone("Picture capture failed")
        return
    }
    val mainHandler = Handler(Looper.getMainLooper())
    PixelCopy.request(surface, bitmap, { result ->
        if (result != PixelCopy.SUCCESS) {
            bitmap.recycle()
            oneXFrame?.recycle()
            onDone("Picture capture failed")
            return@request
        }
        thread {
            val notice = runCatching {
                buildAndExportPictureReport(context, bitmap, oneXFrame, metadata)
            }.getOrElse { "Picture capture failed" }
            bitmap.recycle()
            oneXFrame?.recycle()
            mainHandler.post { onDone(notice) }
        }
    }, mainHandler)
}

/** PNG-encodes both frames, records the bundle, exports it, and returns the notice. Runs off the main thread. */
private fun buildAndExportPictureReport(
    context: Context,
    frame: Bitmap,
    oneXFrame: Bitmap?,
    metadata: PictureReportMetadata,
): String {
    val framePng = pngBytes(frame) ?: return "Picture capture failed"
    val oneXPng = oneXFrame?.let { pngBytes(it) }
    val data = PictureReportData(
        time = PictureReport.timestamp(),
        gameTitle = metadata.gameTitle,
        gameSha = metadata.gameSha,
        chainLabel = metadata.chainLabel,
        colourProfile = metadata.colourProfile,
        dedup = if (metadata.dedup) "on" else "off",
        resolution = metadata.resolution,
        skippedGroups = M1Ablation.skippedKeys(),
        appVersion = APP_VERSION,
        device = "${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE})",
        gpuRenderer = GlFailureReport.gpuRenderer,
        hasFramePng = true,
        hasOneXPng = oneXPng != null,
    )
    val appContext = context.applicationContext
    if (!PictureReport.record(appContext.filesDir, data, framePng, oneXPng)) {
        return "Picture capture failed"
    }
    val bundle = PictureReport.loadBundle(appContext.filesDir)
        ?: return "Picture capture failed"
    return PictureReport.pictureExportNoticeText(
        exportPictureReport(appContext, bundle),
        if (oneXPng != null) 2 else 1,
    )
}

private fun pngBytes(bitmap: Bitmap): ByteArray? = runCatching {
    ByteArrayOutputStream().also {
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
    }.toByteArray()
}.getOrNull()
