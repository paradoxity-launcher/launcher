// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.skin

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.util.Log
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Packs a plain wav as AAC with Android's own packer: a tenth of the size, and nobody hears a difference behind a menu. */
internal object PackedMusic {
    /** What the head of a wav says. [at], [size]: where its sound lies. */
    class Wav(val channels: Int, val rate: Int, val at: Long, val size: Long)

    fun read(file: RandomAccessFile): Wav? {
        fun part(at: Long, size: Int) = ByteArray(size).also { file.seek(at); file.readFully(it) }.let { ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN) }
        fun ByteBuffer.name(at: Int) = String(array(), at, 4, Charsets.ISO_8859_1)
        if (file.length() < 44 || part(0, 12).let { it.name(0) != "RIFF" || it.name(8) != "WAVE" }) return null
        var at = 12L
        var form: ByteBuffer? = null
        while (at + 8 <= file.length()) {
            val head = part(at, 8)
            val size = head.getInt(4).toLong() and 0xFFFFFFFFL
            when (head.name(0)) {
                "fmt " -> form = part(at + 8, 16)
                "data" -> return form?.takeIf { it.getShort(0).toInt() == 1 && it.getShort(14).toInt() == 16 && it.getShort(2) in 1..2 }
                    ?.let { Wav(it.getShort(2).toInt(), it.getInt(4), at + 8, minOf(size, file.length() - at - 8)) }
            }
            at += 8 + size + (size and 1)
        }
        return null
    }

    fun pack(from: File, to: File): Boolean = runCatching { RandomAccessFile(from, "r").use { f -> read(f)?.let { pack(f, it, to) } ?: false } }
        .onFailure { Log.w("Paradox", "The music can't be packed", it) }.getOrDefault(false)

    private fun pack(file: RandomAccessFile, wav: Wav, to: File): Boolean {
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        val muxer = MediaMuxer(to.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var track = -1
        try {
            codec.configure(MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, wav.rate, wav.channels).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, 64_000 * wav.channels)
            }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            file.seek(wav.at)
            val step = 2 * wav.channels
            val info = MediaCodec.BufferInfo()
            var read = 0L
            var all = false
            while (true) {
                if (!all) codec.dequeueInputBuffer(WAIT_US).takeIf { it >= 0 }?.let { i ->
                    val room = codec.getInputBuffer(i)!!
                    val n = minOf(room.remaining().toLong() / step * step, wav.size - read).toInt()
                    val time = read / step * 1_000_000 / wav.rate
                    if (n < step) { all = true; codec.queueInputBuffer(i, 0, 0, time, MediaCodec.BUFFER_FLAG_END_OF_STREAM) }
                    else { room.put(ByteArray(n).also(file::readFully)); codec.queueInputBuffer(i, 0, n, time, 0); read += n }
                }
                val o = codec.dequeueOutputBuffer(info, WAIT_US)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) { track = muxer.addTrack(codec.outputFormat); muxer.start() }
                if (o < 0) continue
                if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) muxer.writeSampleData(track, codec.getOutputBuffer(o)!!, info)
                codec.releaseOutputBuffer(o, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
            muxer.stop()
            return track >= 0
        } finally {
            runCatching { codec.release() }
            runCatching { muxer.release() }
        }
    }

    private const val WAIT_US = 10_000L
}
