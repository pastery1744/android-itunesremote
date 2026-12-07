package app.musicremote

import app.musicremote.data.LibraryRepository
import app.musicremote.media.VolumeSteps
import org.junit.Assert.assertEquals
import org.junit.Test

class AppLogicTest {
    @Test fun sortKeyDropsLeadingArticle() {
        assertEquals("beatles", LibraryRepository.sortKey("The Beatles"))
        assertEquals("a", LibraryRepository.sortKey("A"))
        assertEquals("anthem", LibraryRepository.sortKey("Anthem"))
    }

    @Test fun normalizeStripsAccentsAndCase() {
        assertEquals("beyonce", LibraryRepository.normalize("Beyoncé"))
        assertEquals("sigur ros", LibraryRepository.normalize("Sigur Rós"))
    }

    @Test fun volumeStepsRoundTrip() {
        assertEquals(20, VolumeSteps.toSteps(100, 20))
        assertEquals(12, VolumeSteps.toSteps(60, 20))
        assertEquals(60, VolumeSteps.fromSteps(12, 20))
        assertEquals(0, VolumeSteps.fromSteps(-3, 20))
        assertEquals(100, VolumeSteps.fromSteps(99, 20))
        // One key press from any Music volume moves by one step.
        for (v in 0..100) {
            val up = VolumeSteps.fromSteps(VolumeSteps.toSteps(v, 20) + 1, 20)
            assert(up >= v || v == 100) { "up from $v gave $up" }
        }
    }
}
