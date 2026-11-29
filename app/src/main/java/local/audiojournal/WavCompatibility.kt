package local.audiojournal

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import kotlin.math.roundToInt

internal fun waveContainer(file: File): String? =
    runCatching { RandomAccessFile(file, "r").use { it.waveContainer() } }.getOrNull()

internal fun isWaveFile(file: File): Boolean = waveContainer(file) != null

internal fun wavCacheFile(directory: File, original: File) = File(directory, "wav-${original.name}.wav")

private data class WaveFormat(val floating: Boolean, val channels: Int, val rate: Int, val bits: Int, val big: Boolean)
private data class Wave(val format: WaveFormat, val offset: Long, val bytes: Long)

private fun RandomAccessFile.fourCC(): String {
    val bytes = ByteArray(4)
    readFully(bytes)
    return bytes.toString(Charsets.US_ASCII)
}

private fun RandomAccessFile.le(count: Int, big: Boolean = false): Long {
    var result = 0L
    repeat(count) { result = result or (readUnsignedByte().toLong() shl ((if (big) count - 1 - it else it) * 8)) }
    return result
}

private fun RandomAccessFile.wave64Id(): String {
    val id = fourCC()
    val part = le(4)
    val tail = le(8)
    return if (part == 0x11d3acf3L && tail == 0x8adb8e4fc000d18cUL.toLong()) id else ""
}

private fun RandomAccessFile.waveContainer(): String? {
    val key = fourCC()
    return when (key) {
        "RIFF", "RF64", "BW64", "RIFX" -> {
            le(4)
            key.takeIf { fourCC() == "WAVE" }
        }
        "riff" -> {
            if (le(8) != 0xdb28d6a511cf912eUL.toLong() || le(4) != 0xc104L) return null
            le(8)
            "Wave64".takeIf { wave64Id() == "wave" }
        }
        else -> null
    }
}

private fun readWave(file: File): Wave = RandomAccessFile(file, "r").use { input ->
    val container = input.waveContainer() ?: throw IOException("无法识别 WAV 文件头")
    val big = container == "RIFX"
    val wide = container == "Wave64"
    val rf64 = container == "RF64" || container == "BW64"
    val chunkHeader = if (wide) 24 else 8
    val alignment = if (wide) 8 else 2
    var extendedSize: Long? = null
    var format: WaveFormat? = null
    var data: Pair<Long, Long>? = null
    while (input.filePointer + chunkHeader <= input.length()) {
        val origin = input.filePointer
        val type = if (wide) input.wave64Id() else input.fourCC()
        val declared = input.le(if (wide) 8 else 4, big)
        val size = when {
            wide -> declared - chunkHeader
            rf64 && type == "data" && declared == 0xffffffffL ->
                extendedSize ?: throw IOException("$container 缺少音频长度")
            else -> declared
        }
        val start = input.filePointer
        if (size < 0 || size > input.length() - start) throw IOException("WAV 文件数据不完整")
        when (type) {
            "ds64" -> if (rf64 && size >= 28) {
                input.le(8)
                extendedSize = input.le(8)
            }
            "fmt " -> {
                if (size < 16) throw IOException("WAV 编码信息不完整")
                var encoding = input.le(2, big).toInt()
                val channels = input.le(2, big).toInt()
                val rate = input.le(4, big).toInt()
                input.le(4, big)
                val frame = input.le(2, big).toInt()
                val bits = input.le(2, big).toInt()
                if (encoding == 0xfffe) {
                    if (size < 40) throw IOException("WAV 扩展编码信息不完整")
                    input.seek(start + 24)
                    encoding = input.le(4, big).toInt()
                    if (input.le(2, big) != 0L || input.le(2, big) != 0x10L ||
                        input.le(8) != 0x719b3800aa000080L) {
                        throw IOException("不支持这个 WAV 扩展编码")
                    }
                }
                val supported = when (encoding) {
                    1 -> bits in listOf(8, 16, 24, 32)
                    3 -> bits == 32 || bits == 64
                    else -> false
                }
                if (!supported || channels !in 1..2 || rate !in 8_000..384_000 || frame != channels * (bits / 8)) {
                    val codec = encoding.toString(16).uppercase()
                    throw IOException("$container · 编码 0x$codec · ${channels} 声道 · ${bits} 位，超出兼容模式范围")
                }
                format = WaveFormat(encoding == 3, channels, rate, bits, big)
            }
            "data" -> if (data == null) data = start to size
        }
        if (format != null && data != null) break
        val chunkBytes = start + size - origin
        input.seek(start + size + (alignment - chunkBytes % alignment) % alignment)
    }
    val info = format ?: throw IOException("WAV 缺少编码信息")
    val samples = data ?: throw IOException("WAV 缺少音频数据")
    Wave(info, samples.first, samples.second)
}

internal fun makeCompatibleWave(source: File, destination: File) {
    val wave = readWave(source)
    val format = wave.format
    val bytesPerSample = format.bits / 8
    val frames = wave.bytes / (bytesPerSample * format.channels)
    if (frames == 0L) throw IOException("WAV 没有音频数据")
    // Common high-resolution rates downsample evenly, e.g. 96 kHz to 48 kHz.
    val group = (format.rate + 47_999) / 48_000
    val rate = format.rate / group
    val outputFrames = (frames + group - 1) / group
    val dataBytes = outputFrames * format.channels * 2
    if (dataBytes > 0xffffffffL - 36) throw IOException("WAV 文件过大")
    val stream = FileInputStream(source)
    stream.use { raw ->
        raw.channel.position(wave.offset)
        val input = BufferedInputStream(raw)
        BufferedOutputStream(destination.outputStream()).use { output ->
            output.write("RIFF".toByteArray(Charsets.US_ASCII))
            output.le(36 + dataBytes, 4)
            output.write("WAVEfmt ".toByteArray(Charsets.US_ASCII))
            output.le(16, 4)
            output.le(1, 2)
            output.le(format.channels.toLong(), 2)
            output.le(rate.toLong(), 4)
            output.le(rate.toLong() * format.channels * 2, 4)
            output.le((format.channels * 2).toLong(), 2)
            output.le(16, 2)
            output.write("data".toByteArray(Charsets.US_ASCII))
            output.le(dataBytes, 4)
            var remaining = frames
            val values = IntArray(format.channels)
            while (remaining > 0) {
                val count = minOf(group.toLong(), remaining).toInt()
                values.fill(0)
                repeat(count) {
                    for (channel in values.indices) values[channel] += input.readSample(format)
                }
                for (value in values) output.le((value / count).toLong(), 2)
                remaining -= count
            }
        }
    }
}

private fun InputStream.readSample(format: WaveFormat): Int {
    var value = 0L
    repeat(format.bits / 8) { byte ->
        val part = read()
        if (part < 0) throw IOException("WAV 音频数据提前结束")
        val shift = if (format.big) format.bits / 8 - 1 - byte else byte
        value = value or (part.toLong() shl (shift * 8))
    }
    if (format.floating) {
        val amplitude = if (format.bits == 32) Float.fromBits(value.toInt()).toDouble() else Double.fromBits(value)
        return if (amplitude.isFinite()) (amplitude.coerceIn(-1.0, 1.0) * 32767).roundToInt() else 0
    }
    return when (format.bits) {
        8 -> (value.toInt() - 128) shl 8
        16 -> value.toShort().toInt()
        24 -> (value.toInt() shl 8) shr 16
        else -> value.toInt() shr 16
    }
}

private fun OutputStream.le(value: Long, bytes: Int) {
    repeat(bytes) { write((value ushr (it * 8)).toInt() and 0xff) }
}
