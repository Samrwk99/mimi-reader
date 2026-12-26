package com.emogoth.android.phone.mimi.site.engine

import com.google.gson.JsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okio.BufferedSink
import okio.ByteString.Companion.toByteString
import java.io.File
import java.io.InputStream

/**
 * What versions of LynxChan before 2.0, such as endchan's, expect: everything in one piece of data,
 * files included. Files are written straight from storage, because a video wouldn't fit in memory.
 */
internal class OldLynxChanPost(private val captchaId: String?, private val bypassId: String?,
                               private val parameters: JsonObject, private val files: List<File> = emptyList(),
                               private val spoiler: Boolean = false) : RequestBody() {

    override fun contentType() = "application/json".toMediaType()

    override fun writeTo(sink: BufferedSink) {
        val outer = JsonObject().apply {
            captchaId?.let { addProperty("captchaId", it) }
            bypassId?.let { addProperty("bypassId", it) }
            add("auth", JsonObject())
        }
        // Both end in "}", which is left open here for what follows.
        sink.writeUtf8(outer.toString().dropLast(1)).writeUtf8(",\"parameters\":").writeUtf8(parameters.toString().dropLast(1))
        sink.writeUtf8(if (parameters.size() == 0) "\"files\":[" else ",\"files\":[")
        files.forEachIndexed { index, file ->
            val about = JsonObject().apply {
                addProperty("name", file.name)
                addProperty("spoiler", spoiler)
            }
            if (index > 0) sink.writeUtf8(",")
            sink.writeUtf8(about.toString().dropLast(1)).writeUtf8(",\"content\":\"data:${mimeType(file.name)};base64,")
            file.inputStream().use { encode(it, sink) }
            sink.writeUtf8("\"}")
        }
        sink.writeUtf8("]}}")
    }

    private fun encode(input: InputStream, sink: BufferedSink) {
        // Only whole groups of three bytes can be written separately.
        val buffer = ByteArray(3 * 8 * 1024)
        while (true) {
            var filled = 0
            while (filled < buffer.size) {
                val count = input.read(buffer, filled, buffer.size - filled)
                if (count < 0) break
                filled += count
            }
            if (filled == 0) return
            sink.writeUtf8(buffer.toByteString(0, filled).base64())
            if (filled < buffer.size) return
        }
    }
}
