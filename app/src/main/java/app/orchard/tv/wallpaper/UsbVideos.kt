package app.orchard.tv.wallpaper

import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import app.orchard.tv.system.DiagLog

/**
 * One film on a USB drive or the TV's own storage, as MediaStore lists it. [uri] is a
 * `content://media/external/video/media/<id>`: never a file path, so nothing is copied onto the
 * TV and a drive of any size is played in place.
 */
data class UsbVideo(val id: Long, val name: String, val uri: Uri, val size: Long)

/**
 * The videos Android itself has indexed on external storage (a USB drive, an SD card), for the
 * USB video screensaver. Read-only: nothing here writes to, moves or deletes a file.
 *
 * Why MediaStore and not the file system: with targetSdk 34 and scoped storage, the paths a drive
 * is mounted at (`/storage/usb0/...`, `/mnt/usb/...`, and each vendor's own) cannot be walked
 * without SAF, and SAF would ask the owner to pick a folder again for every drive. MediaStore
 * needs one permission and answers the same way on every Android the app runs on (minSdk 21).
 *
 * Nothing is checked with MediaMetadataRetriever before playing: that reader hangs the media
 * server on some TVs (TCL's MPEG-4 extractor, see docs/ARCHITECTURE.md), and a film the decoder
 * cannot open is already dropped by the player (VideoSaver) one at a time.
 */
object UsbVideos {
    /**
     * What is played. Wider than the phone upload's MP4/MOV (ScreensaverVideos.titleOf), because
     * a drive holds whatever the owner put on it; whether a film decodes is the TV's own business,
     * and one that does not is skipped in a few seconds rather than refused up front.
     */
    private val EXTENSIONS = setOf("mp4", "mov", "m4v", "mkv", "webm", "avi", "ts", "mpeg", "mpg", "3gp")

    /** The columns [all] reads; the names come from MediaStore, never from the owner's files. */
    private val PROJECTION = arrayOf(
        MediaStore.Video.Media._ID,
        MediaStore.Video.Media.DISPLAY_NAME,
        MediaStore.Video.Media.SIZE,
        MediaStore.Video.Media.DURATION,
    )

    /** How many films one screensaver session plays; a drive can hold thousands. */
    const val MAX_VIDEOS = 500

    /**
     * The indexed videos, in the order asked for. Call off the main thread. Empty when the
     * permission is not granted, the drive is not mounted, or the firmware never scanned it: the
     * screensaver then falls back to photos, as with an empty library.
     */
    fun all(context: Context, order: UsbOrder = UsbOrder.Shuffle): List<UsbVideo> {
        val films = query(context)
        DiagLog.i("usb videos: ${films.size} indexed")
        if (films.isEmpty()) return films
        return when (order) {
            UsbOrder.Shuffle -> films.shuffled()
            // A drive's own order, by name, so the owner can lay the films out as 1, 2, 3...
            UsbOrder.InOrder -> films.sortedWith(compareBy(NaturalOrder) { it.name })
        }.take(MAX_VIDEOS)
    }

    /** What MediaStore answers, unfiltered and in its own order; null when the query fails. */
    private fun query(context: Context): List<UsbVideo> {
        val resolver = context.contentResolver
        val cursor = try {
            resolver.query(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                PROJECTION,
                // Indexed rows only: an empty file, and a row with no length yet, play nothing.
                "${MediaStore.Video.Media.SIZE} > 0",
                null,
                "${MediaStore.Video.Media.DISPLAY_NAME} ASC",
            )
        } catch (e: Exception) {
            // SecurityException without the permission, or a vendor MediaProvider that throws.
            DiagLog.i("usb videos: query failed: ${e.javaClass.simpleName}")
            null
        } ?: return emptyList()
        return cursor.use { read(it) }
    }

    /** Every row of [cursor] that is a video Aerial plays. Internal for the tests. */
    internal fun read(cursor: Cursor): List<UsbVideo> {
        val idColumn = cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
        val nameColumn = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
        val sizeColumn = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE)
        val durationColumn = cursor.getColumnIndex(MediaStore.Video.Media.DURATION)
        val films = ArrayList<UsbVideo>()
        while (cursor.moveToNext()) {
            val id = cursor.getLong(idColumn)
            val name = cursor.getString(nameColumn) ?: continue
            val size = cursor.getLong(sizeColumn)
            // A row whose length is unknown, or 0, is one the scanner has not finished with.
            if (size <= 0) continue
            // DURATION is absent on some Android 5 firmwares; there the row is taken as it is.
            if (durationColumn >= 0 && !cursor.isNull(durationColumn) && cursor.getLong(durationColumn) <= 0) continue
            if (!isVideo(name)) continue
            films += UsbVideo(id, name, uriOf(id), size)
        }
        return films
    }

    /** Whether [name] ends in one of the [EXTENSIONS]. Internal for the tests. */
    internal fun isVideo(name: String): Boolean {
        val dot = name.lastIndexOf('.')
        return dot > 0 && dot < name.length - 1 && name.substring(dot + 1).lowercase() in EXTENSIONS
    }

    /** The `content://` address of the indexed video [id]; playable by ExoPlayer as it is. */
    private fun uriOf(id: Long): Uri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id)

    /**
     * Whether the permission to read the TV's videos is held. On Android 13 and later that is
     * READ_MEDIA_VIDEO, before it READ_EXTERNAL_STORAGE. A TV with neither shows photos instead.
     * Through ContextCompat, as everywhere else here: Context.checkSelfPermission is Android 6 and
     * later, and Aerial runs from Android 5.0 (apps/StandIn.kt).
     */
    fun permitted(context: Context): Boolean {
        val permission = if (Build.VERSION.SDK_INT >= 33) "android.permission.READ_MEDIA_VIDEO"
        else "android.permission.READ_EXTERNAL_STORAGE"
        return ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    }

    /**
     * Names as a person reads them: the runs of digits compare as numbers, so `ep2.mp4` comes
     * before `ep10.mp4`, and the rest compares without regard to case.
     */
    internal object NaturalOrder : Comparator<String> {
        override fun compare(a: String, b: String): Int {
            var i = 0
            var j = 0
            while (i < a.length && j < b.length) {
                val x = a[i]
                val y = b[j]
                if (x.isDigit() && y.isDigit()) {
                    // Skip leading zeros so 007 and 7 are the same number, and the shorter run
                    // (fewer digits) is the smaller one only when the values are equal.
                    var startI = i
                    var startJ = j
                    while (startI < a.length && a[startI] == '0') startI++
                    while (startJ < b.length && b[startJ] == '0') startJ++
                    var endI = startI
                    var endJ = startJ
                    while (endI < a.length && a[endI].isDigit()) endI++
                    while (endJ < b.length && b[endJ].isDigit()) endJ++
                    val digitsI = endI - startI
                    val digitsJ = endJ - startJ
                    if (digitsI != digitsJ) return digitsI - digitsJ
                    for (k in 0 until digitsI) {
                        val diff = a[startI + k] - b[startJ + k]
                        if (diff != 0) return diff
                    }
                    i = endI
                    j = endJ
                } else {
                    val diff = x.lowercaseChar().compareTo(y.lowercaseChar())
                    if (diff != 0) return diff
                    i++
                    j++
                }
            }
            return (a.length - i) - (b.length - j)
        }
    }
}

/** The order the USB video screensaver plays in; chosen in Personalize and on the phone page. */
enum class UsbOrder(val key: String) {
    /** A different order every time, as the owner's own videos have always played. */
    Shuffle("shuffle"),
    /** By name, 1, 2, 3..., for a drive laid out as a sequence. */
    InOrder("in_order");

    companion object {
        fun of(key: String?) = entries.firstOrNull { it.key == key } ?: Shuffle
    }
}
