package com.madgooze.fityoub

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ScaleProfileTest {
    @Test
    fun `a blank profile can complete consecutive weigh-ins`() {
        val profile = ScaleProfile(null, null, null, null)
        val session = profile.newSession()
        val commands = session.ingest(weight(7250, 0x81), 0)
        assertEquals(0xc1, commands.first()[2].toInt() and 0xff)
        assertEquals(72.5, session.lockedKg!!, 0.0)
        assertEquals(true, session.done)
        assertNull(profile.estimate(session))

        session.ingest(weight(0, 0), 200)
        assertNull(session.lockedKg)
        session.ingest(weight(7330, 0x81), 400)
        assertEquals(73.3, session.lockedKg!!, 0.0)
    }

    @Test
    fun `transport defaults cannot produce an estimate for a missing profile field`() {
        val profile = ScaleProfile(30, 170, true, true)
        val session = profile.newSession()
        session.ingest(weight(7250, 0x81), 0)
        val limbs = listOf("leftArm", "rightArm", "leftLeg", "rightLeg")
        for (segment in limbs + "trunk") {
            session.impedance.z20[segment] = packImpedance(if (segment == "trunk") 300L else 2500L)
            session.impedance.z100[segment] = packImpedance(if (segment == "trunk") 250L else 2200L)
        }
        assertNull(profile.copy(age = null).estimate(session))
        assertNull(profile.copy(heightCm = null).estimate(session))
        assertNull(profile.copy(male = null).estimate(session))
        assertNull(profile.copy(caucasian = null).estimate(session))
        assertNotNull(profile.estimate(session))
    }

    private fun packImpedance(value: Long): Long =
        (value and 0xf) or ((value and 0xf0) shl 4) or ((value and 0xf00) shl 8)

    private fun weight(raw: Int, flags: Int): ByteArray = byteArrayOf(
        0xfa.toByte(), 8, 0xd0.toByte(), flags.toByte(), 0, 0x20, (raw shr 8).toByte(), raw.toByte(),
    )
}
