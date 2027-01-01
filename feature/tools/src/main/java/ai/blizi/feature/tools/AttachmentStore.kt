package ai.blizi.feature.tools

import java.io.File

/** A stored attachment (screenshot, file, etc.) that can be attached to a tool outcome. */
data class Attachment(
    val id: String,
    val name: String,
    val mimeType: String,
    val sizeBytes: Long,
    val file: File?,
)

/** Minimal attachment store: saves bytes to the app's files directory. */
class AttachmentStore(private val filesDir: File) {
    fun importBytes(name: String, bytes: ByteArray, forModel: Boolean = true): Attachment {
        val file = File(filesDir, "attachments/${System.currentTimeMillis()}_$name")
        file.parentFile.mkdirs()
        file.writeBytes(bytes)
        return Attachment(
            id = file.absolutePath,
            name = name,
            mimeType = if (name.endsWith(".jpg") || name.endsWith(".jpeg")) "image/jpeg" else "application/octet-stream",
            sizeBytes = bytes.size.toLong(),
            file = file,
        )
    }
}
