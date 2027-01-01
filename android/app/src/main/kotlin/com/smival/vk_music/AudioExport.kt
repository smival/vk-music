package com.smival.vk_music

import android.content.ContentValues
import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceInputStream
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.dash.manifest.DashManifestParser
import androidx.media3.exoplayer.dash.manifest.RangedUri
import java.io.File
import java.io.OutputStream
import java.util.concurrent.CancellationException

internal class AudioExportError(message: String) : Exception(message)

internal class AudioExport(private val context: Context, private val source: DataSource.Factory) {
    @Volatile var cancelled = false
    private fun checkRunning() {
        if (cancelled || Thread.currentThread().isInterrupted) throw CancellationException()
    }

    private fun segments(song: Song): List<DataSpec> {
        val uri = Uri.parse(song.url)
        if (song.mp4) return listOf(DataSpec(uri))
        val manifest = DataSourceInputStream(source.createDataSource(), DataSpec(uri)).use {
            DashManifestParser().parse(uri, it)
        }
        if (manifest.dynamic || manifest.periodCount != 1) {
            throw AudioExportError("Скачивание доступно только для статического DASH с одним периодом")
        }
        val audio = manifest.getPeriod(0).adaptationSets.filter { it.type == C.TRACK_TYPE_AUDIO }
            .flatMap { it.representations }
            .filter {
                it.format.drmInitData == null && it.format.containerMimeType in
                    listOf("audio/mp4", "application/mp4", null)
            }
            .maxByOrNull { it.format.bitrate } ?: throw AudioExportError("В потоке нет доступной аудиодорожки MP4")
        val base = audio.baseUrls.first().url
        fun request(range: RangedUri): DataSpec {
            val address = range.resolveUri(base)
            val host = address.host.orEmpty()
            require(address.scheme == "https" && address.userInfo == null && address.port in listOf(-1,443))
            require(host.endsWith(".okcdn.ru") || host.endsWith(".mycdn.me"))
            return DataSpec(address, range.start, range.length)
        }
        val index = audio.index ?: return listOf(request(RangedUri("", 0, C.LENGTH_UNSET.toLong())))
        val count = index.getSegmentCount(manifest.getPeriodDurationUs(0))
        if (count !in 1L..100000L) throw AudioExportError("Не удалось определить число сегментов DASH")
        return buildList {
            audio.initializationUri?.let { add(request(it)) }
            for (i in 0L until count) add(request(index.getSegmentUrl(index.firstSegmentNum+i)))
        }
    }

    private fun copy(song: Song, output: OutputStream, progress: (Int) -> Unit) {
        val parts = segments(song)
        val input = source.createDataSource()
        val bytes = ByteArray(64 * 1024)
        var last = -1
        parts.forEachIndexed { index, spec ->
            checkRunning()
            try {
                val size = input.open(spec)
                var read = 0L
                while (true) {
                    checkRunning()
                    val n = input.read(bytes, 0, bytes.size)
                    if (n == C.RESULT_END_OF_INPUT) break
                    output.write(bytes, 0, n)
                    read += n
                    val fraction = if (size > 0) read.toDouble()/size else 0.0
                    val percent = ((index + fraction)*99/parts.size).toInt()
                    if (percent > last) {
                        progress(percent)
                        last = percent
                    }
                }
                check(read > 0 && (size < 0 || size == read))
            } finally {
                input.close()
            }
        }
    }

    private fun validate(file: File, song: Song) {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.path)
            if (extractor.trackCount != 1 ||
                extractor.getTrackFormat(0).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") != true) {
                throw AudioExportError("Ожидался файл с одной аудиодорожкой")
            }
            extractor.selectTrack(0)
            // AAC encoder priming can place the first sample before zero.
            // Only the track index reliably identifies end-of-input.
            val first = extractor.sampleTime
            var last: Long? = null
            while (extractor.sampleTrackIndex >= 0) {
                checkRunning()
                require(extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_ENCRYPTED == 0)
                last = extractor.sampleTime
                if (!extractor.advance()) break
            }
            if (last == null) throw AudioExportError("В файле нет аудиоданных")
            val durationMs = (last - first) / 1000
            if (song.seconds > 0 && kotlin.math.abs(durationMs - song.seconds*1000L) > 2500) {
                throw AudioExportError("Длительность файла ${durationMs/1000} с, ожидалось ${song.seconds} с")
            }
        } finally {
            extractor.release()
        }
    }

    fun save(song: Song, bitrate: Int, progress: (Int) -> Unit): String {
        val base = (song.artist + " - " + song.name).replace(Regex("""[\\/:*?"<>|\p{Cntrl}]"""), "_")
            .trim(' ','.').take(60).ifBlank { "Track" }
        val original = File.createTempFile("audio-", ".m4a", context.cacheDir)
        var converted: File? = null
        try {
            original.outputStream().buffered().use { output ->
                copy(song, output) { progress(if (bitrate == 0) it else it / 2) }
            }
            validate(original, song)
            checkRunning()
            if (bitrate == 0) return saveFile(original, base)
            val target = File.createTempFile("audio-", ".mp3", context.cacheDir)
            converted = target
            var last = 49
            convertMp3(original, target, bitrate) { timeUs ->
                checkRunning()
                val percent = 50 + (timeUs * 49 / (song.seconds.coerceAtLeast(1) * 1000000L)).coerceIn(0, 49).toInt()
                if (percent > last) {
                    progress(percent)
                    last = percent
                }
            }
            validate(target, song)
            checkRunning()
            return saveFile(target, base)
        } finally {
            original.delete()
            converted?.delete()
        }
    }

    private fun saveFile(file: File, base: String): String {
        val extension = file.extension
        if (Build.VERSION.SDK_INT < 29) {
            val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            dir.mkdirs()
            var target = File(dir,"$base.$extension")
            var suffix = 1
            while (!target.createNewFile()) target = File(dir,"$base (" + suffix++ + ").$extension")
            try {
                target.outputStream().use { publish(file,it) }
                return target.name
            } catch (e: Exception) {
                target.delete()
                throw e
            }
        }
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "$base.$extension")
            put(MediaStore.MediaColumns.MIME_TYPE, if (extension == "mp3") "audio/mpeg" else "audio/mp4")
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val destination = checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values))
        try {
            checkNotNull(resolver.openOutputStream(destination)).use { publish(file,it) }
            val name = resolver.query(destination, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null,null,null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            check(resolver.update(destination, values,null,null) == 1)
            return name ?: "$base.$extension"
        } catch (e: Exception) {
            resolver.delete(destination,null,null)
            throw e
        }
    }

    private fun publish(file: File, output: OutputStream) {
        file.inputStream().use { input ->
            val buffer = ByteArray(65536)
            while (true) {
                checkRunning()
                val n = input.read(buffer)
                if (n < 0) return
                output.write(buffer,0,n)
            }
        }
    }
}
