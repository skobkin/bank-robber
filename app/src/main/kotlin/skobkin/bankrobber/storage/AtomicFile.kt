package skobkin.bankrobber.storage

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Replaces [file] so that a crash leaves either the old or the new content, never a mix. The
 * directory is not synced, so a power cut shortly afterwards may bring the old content back.
 */
internal fun writeAtomically(file: File, content: String) {
    file.parentFile?.mkdirs()
    val temp = File(file.path + ".tmp")
    FileOutputStream(temp).use {
        it.write(content.toByteArray(Charsets.UTF_8))
        it.fd.sync()
    }
    Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE)
}
