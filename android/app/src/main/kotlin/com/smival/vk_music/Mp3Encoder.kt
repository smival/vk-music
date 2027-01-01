package com.smival.vk_music

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import de.sciss.jump3r.mp3.*
import de.sciss.jump3r.mpg.MPGLib
import java.io.Closeable
import java.io.File
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

// The desktop LameEncoder wrapper uses javax.sound. Feed Android PCM to the core directly.
internal class Mp3Encoder(private val channels: Int, rate: Int, bitrate: Int) : Closeable {
    private val lame = Lame()
    private val flags: LameGlobalFlags
    private val left = IntArray(4096)
    private val right = IntArray(4096)
    private val encoded = ByteArray(16384)

    init {
        require(channels in 1..2 && bitrate in listOf(192, 320))
        val gain = GainAnalysis()
        val bits = BitStream()
        val presets = Presets()
        val tables = QuantizePVT()
        val quantizer = Quantize()
        val tag = VBRTag()
        val version = Version()
        val id3 = ID3Tag()
        val reservoir = Reservoir()
        val huffman = Takehiro()
        val decoder = MPGLib()
        lame.setModules(gain, bits, presets, tables, quantizer, tag, version, id3, decoder)
        bits.setModules(gain, decoder, version, tag)
        id3.setModules(bits, version)
        presets.setModules(lame)
        quantizer.setModules(bits, reservoir, tables, huffman)
        tables.setModules(huffman, reservoir, lame.enc.psy)
        reservoir.setModules(bits)
        huffman.setModules(tables)
        tag.setModules(lame, bits, version)
        flags = lame.lame_init().apply {
            num_channels = channels
            in_samplerate = rate
            out_samplerate = if (rate == 48000) 48000 else 44100
            brate = bitrate
            quality = 3
            bWriteVbrTag = false
            write_id3tag_automatic = false
        }
        check(lame.lame_init_params(flags) == 0 && flags.brate == bitrate)
    }

    fun write(pcm: ByteBuffer, output: OutputStream) {
        val samples = pcm.order(ByteOrder.nativeOrder()).asShortBuffer()
        require(samples.remaining() % channels == 0)
        while (samples.hasRemaining()) {
            val count = minOf(left.size, samples.remaining() / channels)
            for (i in 0 until count) {
                left[i] = samples.get().toInt() shl 16
                if (channels == 2) right[i] = samples.get().toInt() shl 16
            }
            val size = lame.lame_encode_buffer_int(flags, left, right, count, encoded, 0, encoded.size)
            check(size >= 0)
            output.write(encoded, 0, size)
        }
    }

    fun finish(output: OutputStream) {
        val size = lame.lame_encode_flush(flags, encoded, 0, encoded.size)
        check(size >= 0)
        output.write(encoded, 0, size)
    }

    override fun close() { lame.lame_close(flags) }
}

internal fun convertMp3(input: File, target: File, bitrate: Int, tick: (Long) -> Unit) {
    val extractor = MediaExtractor()
    var codec: MediaCodec? = null
    var encoder: Mp3Encoder? = null
    try {
        extractor.setDataSource(input.path)
        extractor.selectTrack(0)
        val format = extractor.getTrackFormat(0)
        val decoder = MediaCodec.createDecoderByType(checkNotNull(format.getString(MediaFormat.KEY_MIME)))
        codec = decoder
        format.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
        decoder.configure(format, null, null, 0)
        decoder.start()
        val origin = extractor.sampleTime
        val info = MediaCodec.BufferInfo()
        var ended = false
        target.outputStream().buffered().use { output ->
            while (true) {
                tick(info.presentationTimeUs)
                val slot = if (ended) -1 else decoder.dequeueInputBuffer(5000)
                if (slot >= 0) {
                    val buffer = checkNotNull(decoder.getInputBuffer(slot))
                    val size = extractor.readSampleData(buffer, 0)
                    if (size < 0) {
                        decoder.queueInputBuffer(slot, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        ended = true
                    } else {
                        decoder.queueInputBuffer(slot, 0, size, extractor.sampleTime - origin, 0)
                        extractor.advance()
                    }
                }
                val index = decoder.dequeueOutputBuffer(info, 5000)
                if (index < 0) continue
                if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                    val pcm = decoder.outputFormat
                    val channels = pcm.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    if (channels !in 1..2 || (pcm.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                            pcm.getInteger(MediaFormat.KEY_PCM_ENCODING) != AudioFormat.ENCODING_PCM_16BIT)) {
                        throw AudioExportError("Для этого трека выберите M4A")
                    }
                    val writer = encoder ?: Mp3Encoder(channels, pcm.getInteger(MediaFormat.KEY_SAMPLE_RATE), bitrate)
                        .also { encoder = it }
                    writer.write(checkNotNull(decoder.getOutputBuffer(index)), output)
                }
                decoder.releaseOutputBuffer(index, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
            checkNotNull(encoder).finish(output)
        }
    } finally {
        encoder?.close()
        codec?.release()
        extractor.release()
    }
}
