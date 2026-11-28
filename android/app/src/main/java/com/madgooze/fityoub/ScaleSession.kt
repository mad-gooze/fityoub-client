package com.madgooze.fityoub

class ScaleSession(sexMale: Boolean, heightCm: Int, age: Int) {
    var liveKg: Double? = null
    var lockedKg: Double? = null
    var stable = false
    var heart: Int? = null
    var done = false
    var fatRequested = false
    var fatAcked = false
    val impedance = Impedance()

    private val userFrame = userInfoFrame(sexMale, heightCm, age)
    private var userInfoStarted = false
    private var userInfoStopped = false
    private var userInfoNext = 0L
    private val outbox = ArrayList<ByteArray>()
    private var heartRequested = false
    private var heartAcked = false
    private var settled = false

    fun ingest(bytes: ByteArray, now: Long = System.currentTimeMillis()): List<ByteArray> {
        if (bytes.size >= 3 && bytes[0] == 0xFA.toByte()) handle(bytes)
        return pollWrites(now)
    }

    fun pollWrites(now: Long = System.currentTimeMillis()): List<ByteArray> {
        val out = ArrayList<ByteArray>()
        if (userInfoStarted && !userInfoStopped && now >= userInfoNext) {
            out.add(userFrame)
            userInfoNext = now + 200
        }
        if (outbox.isNotEmpty()) {
            out.addAll(outbox)
            outbox.clear()
        }
        return out
    }

    private fun handle(bytes: ByteArray) {
        if (!userInfoStarted) {
            userInfoStarted = true
            userInfoNext = 0
        }
        if (bytes[1] == 0x09.toByte()) userInfoStopped = true

        val cmd = bytes[2].toInt() and 0xff
        val flags = bytes.getOrNull(3)?.toInt()?.and(0xff) ?: 0
        val bit0 = flags and 0x01 != 0
        val bit1 = flags and 0x02 != 0
        val bit7 = flags and 0x80 != 0

        if (cmd == 0xd0 && bytes.size >= 8) {
            val raw = ((bytes[6].toInt() and 0xff) shl 8) or (bytes[7].toInt() and 0xff)
            val divisorCode = (bytes[5].toInt() shr 4) and 0xf
            val kg = decodeWeight(raw, divisorCode)
            if (settled && (kg == null || kg < 1.0)) {
                clearReading()
            } else if (kg != null && kg > 0) {
                liveKg = kg
                if (bit0 && kg >= 1 && kg != lockedKg) {
                    lockedKg = kg
                    stable = true
                    queue(byteArrayOf(0xFD.toByte(), 0x07, 0xD0.toByte(), 0x01, 0x00, 0x00))
                }
                if (!bit0) stable = false
                val held = lockedKg
                if (!bit1 && bit7 && held != null && held >= 1 && !done) {
                    done = true
                    settled = true
                }
            }
        }

        if (cmd == 0xd1 && bit0 && !fatRequested) {
            fatRequested = true
            queue(byteArrayOf(0xFD.toByte(), 0x08, 0xD1.toByte(), 0x00, 0x11, 0x00, 0x00))
        }
        if (cmd == 0xd1 && bit0 && fatRequested && bytes.size > 5 && bytes[5] != 0.toByte() && bytes.size >= 16) {
            readImpedance(bytes, 6)
            readImpedance(bytes, 11)
            if (!impedance.complete()) {
                queue(byteArrayOf(0xFD.toByte(), 0x08, 0xD1.toByte(), 0x00, bytes[4], 0x00, 0x00))
            } else if (bit1 && !fatAcked) {
                fatAcked = true
                queue(byteArrayOf(0xFD.toByte(), 0x08, 0xD1.toByte(), 0x01, bytes[4], 0x00, 0x00))
            }
        }

        if (cmd == 0xd2 && bit1 && !heartRequested) {
            heartRequested = true
            queue(byteArrayOf(0xFD.toByte(), 0x07, 0xD2.toByte(), 0x00, 0x00, 0x00))
        }
        if (cmd == 0xd2 && bit1 && bit7 && heartRequested && bytes.size > 5) {
            val bpm = bytes[5].toInt() and 0xff
            if (bpm in 1..300) heart = bpm
            if (!heartAcked) {
                heartAcked = true
                queue(byteArrayOf(0xFD.toByte(), 0x07, 0xD2.toByte(), 0x01, 0x00, 0x00))
                val held = lockedKg
                if (held != null && held >= 1) {
                    done = true
                    settled = true
                }
            }
        }
    }

    private fun readImpedance(bytes: ByteArray, offset: Int) {
        val meta = bytes[offset].toInt() and 0xff
        val freq = FREQS[(meta shr 4) and 0xf] ?: return
        val part = PARTS[meta and 0xf] ?: return
        val value = ((bytes[offset + 1].toLong() and 0xff) shl 24) or
            ((bytes[offset + 2].toLong() and 0xff) shl 16) or
            ((bytes[offset + 3].toLong() and 0xff) shl 8) or
            (bytes[offset + 4].toLong() and 0xff)
        if (freq == "z20") impedance.z20[part] = value else impedance.z100[part] = value
    }

    private fun clearReading() {
        liveKg = null
        lockedKg = null
        stable = false
        heart = null
        done = false
        fatRequested = false
        fatAcked = false
        heartRequested = false
        heartAcked = false
        impedance.z20.clear()
        impedance.z100.clear()
        settled = false
    }

    private fun queue(bytes: ByteArray) {
        outbox.add(withChecksum(bytes))
    }

    class Impedance {
        val z20 = HashMap<String, Long>()
        val z100 = HashMap<String, Long>()

        fun complete(): Boolean {
            return PARTS.values.all { z20[it] != null && z100[it] != null }
        }
    }

    companion object {
        private val DIVISORS = mapOf(0 to 1, 1 to 10, 2 to 100, 3 to 1000, 4 to 20, 5 to 200)
        private val PARTS = mapOf(2 to "leftArm", 3 to "rightArm", 4 to "leftLeg", 5 to "rightLeg", 10 to "trunk")
        private val FREQS = mapOf(2 to "z20", 5 to "z100")

        fun decodeWeight(raw: Int, divisorCode: Int): Double? {
            val divisor = DIVISORS[divisorCode] ?: return null
            if (raw < 1000) return raw.toDouble() / divisor
            val tenths = (raw + 5) / 10
            val den = divisor / 10
            if (den == 0) return raw.toDouble() / divisor
            return tenths.toDouble() / den
        }

        private fun userInfoFrame(sexMale: Boolean, heightCm: Int, age: Int): ByteArray {
            return withChecksum(
                byteArrayOf(
                    0xFD.toByte(), 0x12, 0xC1.toByte(), 0x00, 0x01, 0x00,
                    if (sexMale) 0x01 else 0x00,
                    (heightCm and 0xff).toByte(),
                    (age and 0xff).toByte(),
                    0x00, 0x20, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
                ),
            )
        }

        private fun withChecksum(bytes: ByteArray): ByteArray {
            var x = 0
            for (b in bytes) x = x xor (b.toInt() and 0xff)
            return bytes + x.toByte()
        }
    }
}
