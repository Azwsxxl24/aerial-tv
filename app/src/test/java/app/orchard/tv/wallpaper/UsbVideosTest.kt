package app.orchard.tv.wallpaper

import android.database.MatrixCursor
import android.provider.MediaStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class UsbVideosTest {
    private val columns = arrayOf(
        MediaStore.Video.Media._ID,
        MediaStore.Video.Media.DISPLAY_NAME,
        MediaStore.Video.Media.SIZE,
        MediaStore.Video.Media.DURATION,
    )

    private fun cursor(vararg rows: Array<Any?>) = MatrixCursor(columns).apply { rows.forEach { addRow(it) } }

    private fun row(id: Long, name: String, size: Long = 1_000, duration: Long? = 5_000) =
        arrayOf<Any?>(id, name, size, duration)

    @Test
    fun readsIndexedVideosWithTheirContentAddresses() {
        val films = UsbVideos.read(cursor(row(7, "trip.mp4"), row(9, "party.mov")))
        assertEquals(listOf(7L, 9L), films.map { it.id })
        assertEquals(listOf("trip.mp4", "party.mov"), films.map { it.name })
        assertEquals("content://media/external/video/media/7", films.first().uri.toString())
    }

    @Test
    fun skipsWhatIsNotAPlayableVideo() {
        val films = UsbVideos.read(
            cursor(
                row(1, "holiday.mp4"),
                // Not a video: a photo or a subtitle beside the films on the same drive.
                row(2, "cover.jpg"),
                row(3, "notes.txt"),
                // A file the scanner has not finished with, and an empty one.
                row(4, "half.mp4", size = 0),
                row(5, "indexed-later.mp4", duration = 0),
                row(6, "noextension"),
                row(7, ".mp4"),
            ),
        )
        assertEquals(listOf("holiday.mp4"), films.map { it.name })
    }

    @Test
    fun aRowWithNoNameOrNoLengthIsLeftOut() {
        val films = UsbVideos.read(cursor(arrayOf<Any?>(1, null, 1_000, 5_000), row(2, "ok.mp4")))
        assertEquals(listOf("ok.mp4"), films.map { it.name })
    }

    @Test
    fun takesEveryVideoExtensionWhateverItsCase() {
        listOf("a.mp4", "b.MOV", "c.M4V", "d.mkv", "e.webm", "f.avi", "g.ts", "h.mpeg", "i.mpg", "j.3gp")
            .forEach { assertTrue(it, UsbVideos.isVideo(it)) }
        listOf("a.jpg", "b.mp3", "c.mp4.txt", "d.", "e", ".mp4")
            .forEach { assertFalse(it, UsbVideos.isVideo(it)) }
    }

    @Test
    fun namesReadAsNumbersNotAsLetters() {
        val sorted = listOf("ep10.mp4", "ep2.mp4", "ep1.mp4", "Ep3.mp4")
            .sortedWith(UsbVideos.NaturalOrder)
        assertEquals(listOf("ep1.mp4", "ep2.mp4", "Ep3.mp4", "ep10.mp4"), sorted)
    }

    @Test
    fun leadingZerosAndEqualNamesDoNotDecideTheOrder() {
        assertEquals(0, UsbVideos.NaturalOrder.compare("007.mp4", "7.mp4"))
        assertEquals(0, UsbVideos.NaturalOrder.compare("Film.mp4", "film.mp4"))
        assertTrue(UsbVideos.NaturalOrder.compare("a.mp4", "b.mp4") < 0)
        assertTrue(UsbVideos.NaturalOrder.compare("b.mp4", "a.mp4") > 0)
        // A name that runs out first is the shorter one.
        assertTrue(UsbVideos.NaturalOrder.compare("clip.mp4", "clip2.mp4") < 0)
    }

    @Test
    fun anEmptyCursorIsAnEmptyList() {
        assertTrue(UsbVideos.read(cursor()).isEmpty())
    }

    @Test
    fun theOrderKeysFallBackToShuffle() {
        assertEquals(UsbOrder.Shuffle, UsbOrder.of(null))
        assertEquals(UsbOrder.Shuffle, UsbOrder.of("nonsense"))
        assertEquals(UsbOrder.InOrder, UsbOrder.of("in_order"))
        assertEquals(UsbOrder.Shuffle, UsbOrder.of("shuffle"))
    }
}
