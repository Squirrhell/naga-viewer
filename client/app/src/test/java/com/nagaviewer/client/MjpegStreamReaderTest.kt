package com.nagaviewer.client

import java.io.ByteArrayInputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class MjpegStreamReaderTest {
    @Test
    fun readsFramesUsingContentLength() {
        val first = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0x01)
        val second = byteArrayOf(0xFF.toByte(), 0xD9.toByte())
        val input = multipartFrame(first) + multipartFrame(second)
        val frames = mutableListOf<ByteArray>()

        MjpegStreamReader(ByteArrayInputStream(input)).readFrames { frame -> frames.add(frame) }

        assertEquals(2, frames.size)
        assertArrayEquals(first, frames[0])
        assertArrayEquals(second, frames[1])
    }

    @Test(expected = IOException::class)
    fun rejectsFramesWithoutContentLength() {
        val input = "--frame\r\nContent-Type: image/jpeg\r\n\r\n".toByteArray(StandardCharsets.US_ASCII)

        MjpegStreamReader(ByteArrayInputStream(input)).readFrames { }
    }

    @Test(expected = IOException::class)
    fun rejectsTruncatedFrames() {
        val input = "--frame\r\nContent-Length: 4\r\n\r\nabc".toByteArray(StandardCharsets.US_ASCII)

        MjpegStreamReader(ByteArrayInputStream(input)).readFrames { }
    }

    private fun multipartFrame(frame: ByteArray): ByteArray {
        val header = "--frame\r\nContent-Type: image/jpeg\r\nContent-Length: ${frame.size}\r\n\r\n"
            .toByteArray(StandardCharsets.US_ASCII)
        return header + frame + "\r\n".toByteArray(StandardCharsets.US_ASCII)
    }
}
