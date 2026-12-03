package com.nagaviewer.client

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.charset.StandardCharsets

internal class MjpegStreamReader(input: InputStream) {
    private val source = BufferedInputStream(input)

    @Throws(IOException::class)
    fun readFrames(onFrame: (ByteArray) -> Unit) {
        while (true) {
            val boundary = readAsciiLine() ?: return
            if (!boundary.startsWith("--")) continue

            var contentLength: Int? = null
            while (true) {
                val header = readAsciiLine() ?: throw IOException("En-têtes MJPEG incomplets.")
                if (header.isEmpty()) break
                if (header.startsWith("Content-Length:", ignoreCase = true)) {
                    contentLength = header.substringAfter(':').trim().toIntOrNull()
                }
            }

            val frameLength = contentLength
                ?: throw IOException("Le flux MJPEG ne fournit pas Content-Length.")
            if (frameLength !in 1..MAX_FRAME_SIZE) {
                throw IOException("Taille d'image MJPEG invalide : $frameLength octets.")
            }

            val frame = ByteArray(frameLength)
            readFully(frame)
            onFrame(frame)
        }
    }

    private fun readFully(buffer: ByteArray) {
        var offset = 0
        while (offset < buffer.size) {
            val count = source.read(buffer, offset, buffer.size - offset)
            if (count < 0) throw IOException("Image MJPEG tronquée.")
            offset += count
        }
    }

    private fun readAsciiLine(): String? {
        val line = ByteArrayOutputStream()
        while (true) {
            val value = source.read()
            if (value < 0) {
                if (line.size() == 0) return null
                break
            }
            if (value == '\n'.code) break
            if (line.size() >= MAX_HEADER_LINE_SIZE) {
                throw IOException("Ligne d'en-tête MJPEG trop longue.")
            }
            line.write(value)
        }

        val bytes = line.toByteArray()
        val length = if (bytes.lastOrNull() == '\r'.code.toByte()) bytes.size - 1 else bytes.size
        return String(bytes, 0, length, StandardCharsets.US_ASCII)
    }

    private companion object {
        const val MAX_FRAME_SIZE = 20 * 1024 * 1024
        const val MAX_HEADER_LINE_SIZE = 8192
    }
}
