package io.github.qc84.pocketsampler

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.time.LocalDateTime
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random
import org.jflac.FLACDecoder
import org.jflac.PCMProcessor
import org.jflac.metadata.StreamInfo
import org.jflac.util.ByteData
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Each file is read back by another program's code, jFLAC, and must be identical. */
class FlacTest {
    private fun snapshot(frames: Int, sound: (Int, Int) -> Float): Snapshot {
        val ring = Ring(maxOf(1, frames), 1000)
        ring.write(FloatArray(frames * CHANNELS) { sound(it / CHANNELS, it % CHANNELS) }, frames)
        return ring.snapshot()
    }

    private fun flac(sound: Snapshot, tags: Map<String, String> = emptyMap()) =
        ByteArrayOutputStream().also { Flac.write(sound, RATE, tags, it) }.toByteArray()

    private fun check(name: String, sound: Snapshot): ByteArray {
        val file = flac(sound)
        // To check them with ffmpeg too: FLAC_DIR=/some/folder ./gradlew test
        System.getenv("FLAC_DIR")?.let { File(it, "$name.flac").writeBytes(file) }
        val decoded = ByteArrayOutputStream()
        val decoder = FLACDecoder(ByteArrayInputStream(file))
        decoder.addPCMProcessor(object : PCMProcessor {
            override fun processStreamInfo(info: StreamInfo) {
                assertEquals(RATE, info.sampleRate)
                assertEquals(24, info.bitsPerSample)
                assertEquals(sound.size.toLong(), info.totalSamples)
            }

            override fun processPCM(data: ByteData) = decoded.write(data.data, 0, data.len)
        })
        decoder.decode()
        val expected = ByteArrayOutputStream()
        for (frame in 0 until sound.size) for (channel in 0 until CHANNELS) {
            val value = sound.sample(frame, channel)
            expected.write(byteArrayOf(value.toByte(), (value shr 8).toByte(), (value shr 16).toByte()))
        }
        assertArrayEquals(name, expected.toByteArray(), decoded.toByteArray())
        return file
    }

    private fun tone(frame: Int, hertz: Double) = (0.5 * sin(2 * PI * hertz * frame / RATE)).toFloat()

    @Test
    fun `music comes back identical, and smaller`() {
        val sound = snapshot(RATE) { frame, channel -> tone(frame, 220.0 + channel) + tone(frame, 1330.0) / 3 }
        assertTrue(check("tones", sound).size < sound.size * FRAME_BYTES * 0.7)
    }

    @Test
    fun `the tags of a sample are read back from its file`() {
        val sound = snapshot(1000) { _, _ -> 0f }
        val tags = listOf("drums", "lo-fi", "été")
        val file = flac(sound, mapOf("TITLE" to "a = b", "GENRE" to joinTags(tags)))
        val read = flacTags(ByteArrayInputStream(file))
        assertEquals("a = b", read["TITLE"])
        assertEquals(tags, splitTags(read["GENRE"]))
        assertEquals(emptyList<String>(), splitTags(flacTags(ByteArrayInputStream(flac(sound)))["GENRE"]))
        // Damaged anywhere: an error that we expect, never another one.
        for (at in file.indices) for (value in listOf(0, 0x7F, 0xFF)) {
            val broken = file.copyOf().also { it[at] = value.toByte() }
            try {
                flacTags(ByteArrayInputStream(broken))
            } catch (_: IOException) {
            }
        }
    }

    @Test
    fun `silence is tiny`() {
        assertTrue(check("silence", snapshot(RATE) { _, _ -> 0f }).size < 1000)
    }

    @Test
    fun `the worst noise is never much bigger than raw sound`() {
        val random = Random(1)
        val sound = snapshot(RATE) { _, _ -> random.nextFloat() * 2 - 1 }
        assertTrue(check("noise", sound).size < sound.size * FRAME_BYTES * 1.01)
    }

    @Test
    fun `full scale jumps, with left and right opposed`() {
        val sound = { frame: Int, channel: Int -> if ((frame + channel) % 2 == 0) 1f else -1f }
        check("jumps", snapshot(10_000, sound))
        // Mostly silent, with rare clicks: small Rice codes, and one huge number.
        check("clicks", snapshot(10_000) { f, c -> if (f % 1500 == 7 + c) -1f else 0f })
    }

    @Test
    fun `left and right alike cost no more than one of them`() {
        val random = Random(2)
        val noise = FloatArray(RATE) { random.nextFloat() / 4 }
        val same = check("mono", snapshot(RATE) { f, _ -> noise[f] })
        assertTrue(same.size < RATE * SAMPLE_BYTES * 1.05)
    }

    @Test
    fun `any length works, even one frame`() {
        for (frames in listOf(1, 2, 3, 4, 5, 15, 17, 4095, 4096, 4097, 8192)) {
            check("length-$frames", snapshot(frames) { f, c -> tone(f, 440.0 * (c + 1)) })
        }
    }

    @Test
    fun `more than 2048 blocks, where the frame number needs 3 bytes`() {
        check("long", snapshot(4096 * 2100) { f, _ -> (f % 100) / 1000f })
    }

    @Test
    fun `tags are written`() {
        val file = String(flac(snapshot(10) { _, _ -> 0f }, mapOf("TITLE" to "caché")))
        assertTrue("TITLE=caché" in file)
    }

    @Test
    fun `a name says when`() {
        assertEquals("catch-20261223-090507", defaultName(LocalDateTime.of(2026, 12, 23, 9, 5, 7)))
        assertEquals("1:05", clock(65))
    }
}
