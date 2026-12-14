package com.hanestl.flule34

import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import java.io.OutputStream
import java.io.IOException

internal enum class DiagnosticEvent { START, NETWORK_FAILURE, HTTP_FAILURE, SETTINGS_READ_FAILURE }

internal class DiagnosticLog(
    private val directory: File,
    private val clock: () -> Instant = { Instant.now() },
    private val fileLimit: Long = 8L * 1024 * 1024,
    private val totalLimit: Long = 48L * 1024 * 1024,
) {
    private val pattern = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}-[0-9]{5}[.]log")

    private fun files() = directory.listFiles().orEmpty().filter {
        it.isFile && pattern.matches(it.name)
    }.sortedBy { it.name }

    private fun remove(file: File) {
        if (!file.delete() && file.exists()) throw IOException("Cannot remove diagnostic log")
    }

    private fun retained(now: Instant, reserve: Long = 0): List<File> {
        val today = now.atZone(ZoneOffset.UTC).toLocalDate()
        val range = today.minusDays(6).toString()..today.toString()
        var size = reserve
        val result = mutableListOf<File>()
        for (file in files().asReversed()) {
            if (file.name.take(10) !in range || size + file.length() > totalLimit) remove(file)
            else { result.add(file); size += file.length() }
        }
        return result.asReversed()
    }

    // Accept no request data, exception messages, account identifiers or free text.
    @Synchronized fun record(event: DiagnosticEvent, code: Int = 0) {
        val now = clock()
        val status = if (event == DiagnosticEvent.HTTP_FAILURE && code in 400..599) " $code" else ""
        val bytes = "$now $event$status\n".toByteArray()
        if (bytes.size > fileLimit || bytes.size > totalLimit) return
        val day = now.atZone(ZoneOffset.UTC).toLocalDate().toString()
        val last = retained(now, bytes.size.toLong()).lastOrNull()?.takeIf { it.name.startsWith(day) }
        val target = if (last != null && last.length() + bytes.size <= fileLimit) last else {
            val index = (last?.nameWithoutExtension?.takeLast(5)?.toInt() ?: -1) + 1
            if (index > 99999) return
            File(directory, "$day-${index.toString().padStart(5, '0')}.log")
        }
        directory.mkdirs()
        target.appendBytes(bytes)
    }

    @Synchronized fun size() = retained(clock()).sumOf { it.length() }
    @Synchronized fun clear() = files().forEach(::remove)
    @Synchronized fun export(output: OutputStream) {
        retained(clock()).forEach { file -> file.inputStream().use { it.copyTo(output) } }
    }
}
