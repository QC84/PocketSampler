package io.github.qc84.pocketsampler

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class UnflacTest {
    @get:Rule val folder = TemporaryFolder()

    private val random = Random(3)
    private val ring = Ring(100_000, 1000).apply {
        // Quiet, then loud, then silent.
        write(FloatArray(200_000) { if (it > 150_000) 0f else (random.nextFloat() - 0.5f) * it / 80_000 }, 100_000)
    }
    private val sound = ring.snapshot()
    private val raw = bytes(sound)
    private val file = ByteArrayOutputStream().also { Flac.write(sound, RATE, mapOf("TITLE" to "é"), it) }.toByteArray()

    private fun bytes(sound: Sound) = ByteArrayOutputStream().also { out -> sound.forEachPart(out::write) }.toByteArray()

    private fun open(input: InputStream, progress: (Float) -> Boolean = { true }) =
        Recording.open(input, "test", folder.root, progress)

    @Test
    fun `what we wrote comes back identical`() {
        val recording = open(ByteArrayInputStream(file))!!
        assertEquals(RATE, recording.rate)
        assertEquals(100_000, recording.size)
        assertFalse(recording.cutShort)
        assertArrayEquals(raw, bytes(recording.slice(0, recording.size)))
        recording.close()
    }

    @Test
    fun `a sample is exactly the sound between the markers`() {
        val recording = open(ByteArrayInputStream(file))!!
        for ((start, end) in listOf(0 to 1, 12_345 to 67_890, 99_999 to 100_000)) {
            val sample = ByteArrayOutputStream()
            Flac.write(recording.slice(start, end), recording.rate, emptyMap(), sample)
            val back = open(ByteArrayInputStream(sample.toByteArray()))!!
            assertArrayEquals(
                raw.copyOfRange(start * FRAME_BYTES, end * FRAME_BYTES), bytes(back.slice(0, back.size)),
            )
        }
    }

    @Test
    fun `no temporary file is left, even when giving up`() {
        open(ByteArrayInputStream(file))!!.close()
        assertNull(open(ByteArrayInputStream(file)) { false })
        assertEquals(0, folder.root.list()!!.size)
    }

    @Test
    fun `a file cut in the middle gives what comes before`() {
        val recording = open(ByteArrayInputStream(file, 0, file.size / 2))!!
        assertTrue(recording.cutShort)
        assertTrue(recording.size > 10_000)
        assertArrayEquals(raw.copyOf(recording.size * FRAME_BYTES), bytes(recording.slice(0, recording.size)))
    }

    @Test
    fun `damage is noticed, and what comes before is kept`() {
        repeat(300) {
            val broken = file.copyOf()
            broken[random.nextInt(broken.size / 4, broken.size)] = random.nextInt().toByte()
            val recording = open(ByteArrayInputStream(broken))!!
            assertArrayEquals(raw.copyOf(recording.size * FRAME_BYTES), bytes(recording.slice(0, recording.size)))
            recording.close()
        }
    }

    @Test
    fun `other files are refused`() {
        assertThrows(NotFlac::class.java) { open(ByteArrayInputStream("RIFF, not FLAC".toByteArray())) }
        assertThrows(NotFlac::class.java) { open(ByteArrayInputStream(ByteArray(0))) }
        // The start of a FLAC file, then nothing.
        assertThrows(EOFException::class.java) { open(ByteArrayInputStream(file, 0, 20)) }
        assertThrows(NotFlac::class.java) { open(ByteArrayInputStream(file, 0, 100)) }
    }

    /** The same file, saying another length in frames. 0: it doesn't say. */
    private fun saying(length: Int) = file.copyOf().also { ByteBuffer.wrap(it).putInt(22, length) }

    private fun fullPhone() = object : File(folder.root.path) {
        override fun getUsableSpace() = 0L
    }

    @Test
    fun `the free space is checked, even if the file doesn't say its length`() {
        assertEquals(100_000, open(ByteArrayInputStream(saying(0)))!!.size)
        for (content in listOf(file, saying(0))) {
            assertThrows(NoSpace::class.java) { Recording.open(ByteArrayInputStream(content), "t", fullPhone()) { true } }
        }
        assertEquals(0, folder.root.list()!!.size)
    }

    @Test
    fun `a file of many hours is refused`() {
        assertThrows(TooLong::class.java) { open(ByteArrayInputStream(saying(1 shl 30))) }
    }

    /** Made by the `flac` program, which guesses in more ways than we do. Each file holds the MD5 of its sound. */
    private fun checkMd5(name: String, content: ByteArray) {
        val flac = Unflac(ByteArrayInputStream(content))
        val bits = ((content[20].toInt() and 1) shl 4 or ((content[21].toInt() and 0xF0) shr 4)) + 1
        val digest = MessageDigest.getInstance("MD5")
        flac.read { left, right, count ->
            for (i in 0 until count) for (channel in listOf(left, right).take(flac.channels)) {
                for (byte in 0 until bits / 8) digest.update((channel[i] shr (24 - bits) shr (8 * byte)).toByte())
            }
            true
        }
        assertFalse(name, flac.cutShort)
        assertArrayEquals(name, content.copyOfRange(26, 42), digest.digest())
    }

    @Test
    fun `files from another program`() {
        for (name in listOf("stereo16", "mono24")) {
            checkMd5(name, javaClass.getResourceAsStream("/$name.flac")!!.readBytes())
        }
    }

    /** UNFLAC_DIR=/some/folder ./gradlew testDebugUnitTest, to check any other files. */
    @Test
    fun `files from a folder`() {
        val files = System.getenv("UNFLAC_DIR")?.let { File(it).listFiles() }
        assumeTrue(files != null)
        for (file in files!!) checkMd5(file.name, file.readBytes())
    }

    // ---- drawing -----------------------------------------------------------

    private fun columns(recording: Recording, view: View, count: Int): Pair<FloatArray, FloatArray> {
        val low = FloatArray(count * CHANNELS)
        val high = FloatArray(count * CHANNELS)
        recording.columns(view, count, low, high)
        return low to high
    }

    @Test
    fun `a click is drawn at its place and its real level, at any zoom`() {
        val size = 1_000_000
        val click = 700_000
        val ring = Ring(size, RATE)
        val sound = FloatArray(size * CHANNELS)
        sound[click * CHANNELS + 1] = -0.5f // on the right only
        ring.write(sound, size)
        val out = ByteArrayOutputStream().also { Flac.write(ring.snapshot(), RATE, emptyMap(), it) }
        val recording = open(ByteArrayInputStream(out.toByteArray()))!!
        for (span in listOf(1_000_000.0, 500_000.0, 50_000.0, 5000.0, 400.0, 64.0)) {
            val view = View(size, click - span / 4, span).scroll(0.0)
            val (low, high) = columns(recording, view, 1000)
            val lowest = (0 until 1000).minBy { low[it * 2 + 1] }
            assertEquals("span $span", -0.5f, low[lowest * 2 + 1], 0.05f)
            assertEquals("span $span", view.share(click.toDouble()) * 1000, lowest.toDouble(), 2.0 + 1000 / span)
            assertTrue((0 until 1000).all { low[it * 2] == 0f && high[it * 2] == 0f })
        }
    }
}
