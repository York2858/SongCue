package io.github.soclear.songcue.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class TtsSpeakHelperTest {

    @Test
    fun `full volume omits param and reduced volume clamps to 0 to 1`() {
        assertNull(TtsSpeakHelper.clampOptionalVolume(1.0f))
        assertNull(TtsSpeakHelper.clampOptionalVolume(1.2f))

        val half = TtsSpeakHelper.clampOptionalVolume(0.5f)
        assertNotNull(half)
        assertEquals(0.5f, half!!, 0.0001f)

        val muted = TtsSpeakHelper.clampOptionalVolume(-0.3f)
        assertNotNull(muted)
        assertEquals(0.0f, muted!!, 0.0001f)
    }
}
