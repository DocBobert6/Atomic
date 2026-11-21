package app.atomic

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import java.io.ByteArrayOutputStream
import java.io.File

// Atomic — cover bitmaps, Android half (alpha.56).
//
// The repository never holds bitmaps: Ready carries only the file,
// and the tile decodes on demand from disk. These are the two
// platform decodes the repository is injected with, plus the
// bounded in-memory tile cache (8 bitmaps, LRU) the tile reads
// through — so a scroll back over the same tiles does not re-decode
// from disk every frame, and a library of a hundred games does not
// hold a hundred bitmaps.
//
// Not in the pure JVM runner (android.graphics) — CI-gated.
// SPDX-License-Identifier: GPL-3.0-or-later

/** Decode cover bytes downsampled to at most 512 px on a side. Null when the bytes are not a decodable image. */
fun decodeCoverBytes(bytes: ByteArray, maxDim: Int = 512): Bitmap? {
    if (!isPngOrJpeg(bytes)) return null
    return try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sampleSizeFor(bounds.outWidth, bounds.outHeight, maxDim)
        }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    } catch (_: Exception) {
        null
    }
}

/** Decode a cover file downsampled to at most 512 px on a side. Null when the file is not a decodable image. */
fun decodeCoverFile(file: File, maxDim: Int = 512): Bitmap? {
    return try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sampleSizeFor(bounds.outWidth, bounds.outHeight, maxDim)
        }
        BitmapFactory.decodeFile(file.absolutePath, opts)
    } catch (_: Exception) {
        null
    }
}

/**
 * Alpha.64 — the tile's blurred wash: the cover downscaled hard
 * (24x16, which is the blur — a filtered upscale back to the
 * tile's 216x144 smears every edge) and darkened ~45% black, so
 * the sharp art in front stays the focus and the wash reads as
 * background, not a second picture. Written atomically to
 * [blurFile]; false, never throwing, when the source does not
 * decode or the write fails. The caller caches the file and
 * regenerates only when the cover is newer than the wash.
 */
fun generateBlurredCover(sourceFile: File, blurFile: File): Boolean {
    return try {
        val src = decodeCoverFile(sourceFile, maxDim = 256) ?: return false
        val tiny = Bitmap.createScaledBitmap(src, 24, 16, true)
        src.recycle()
        val big = Bitmap.createScaledBitmap(tiny, 216, 144, true)
        tiny.recycle()
        Canvas(big).drawColor(0x73000000)
        val out = ByteArrayOutputStream()
        val encoded = big.compress(Bitmap.CompressFormat.PNG, 100, out)
        big.recycle()
        if (!encoded) return false
        writeFileAtomically(blurFile, out.toByteArray())
    } catch (_: Exception) {
        false
    }
}

/**
 * A picked image re-encoded as PNG at most 512 px on a side, for a
 * custom cover. Null when the bytes are not a usable image or the
 * encode fails — the caller writes nothing then.
 */
fun reencodeCoverPng512(bytes: ByteArray): ByteArray? {
    val bitmap = decodeCoverBytes(bytes) ?: return null
    return try {
        ByteArrayOutputStream().also { out ->
            if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) return null
        }.toByteArray()
    } catch (_: Exception) {
        null
    }
}

/**
 * The tile bitmap cache: at most 8 decoded covers, least-recently-used
 * first out. The disk file is the authority — a cache miss just
 * decodes again, and an entry is re-decoded when its file's
 * last-modified time changed (a re-import, a re-fetch, a new custom
 * cover), so no caller has to remember to invalidate anything.
 * Keyed by absolute path, so a fetched cover and a custom cover
 * for the same game never collide.
 */
object CoverBitmapCache {
    const val MAX_ENTRIES: Int = 8

    private data class Entry(val bitmap: Bitmap, val lastModifiedMs: Long)

    private val cache = object : LinkedHashMap<String, Entry>(MAX_ENTRIES, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?): Boolean {
            return size > MAX_ENTRIES
        }
    }

    /** The bitmap for this cover file, decoding on demand on a miss. Null when the file is not a decodable image. */
    @Synchronized
    fun bitmapFor(file: File): Bitmap? {
        val key = file.absolutePath
        val lastModified = file.lastModified()
        val cached = cache[key]
        if (cached != null && cached.lastModifiedMs == lastModified) return cached.bitmap
        val bitmap = decodeCoverFile(file) ?: return null
        cache[key] = Entry(bitmap, lastModified)
        return bitmap
    }

    /** Drop one file from the cache (its cover changed or was removed). */
    @Synchronized
    fun invalidate(file: File) {
        cache.remove(file.absolutePath)
    }

    /** Drop everything (the library changed underneath). */
    @Synchronized
    fun clear() {
        cache.clear()
    }
}
