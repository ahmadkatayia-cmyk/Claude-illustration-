package com.creatiq.penprobe

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.security.DigestInputStream
import java.security.DigestOutputStream
import java.security.MessageDigest

internal const val LEGACY_PROJECT = "legacy"

internal class ProjectStore(private val files: File) {
    private val directory = File(files, "projects")
    private val valid = Regex("legacy|[a-f0-9]{32}")
    private fun project(id: String): File {
        require(valid.matches(id))
        return File(directory, "$id.sketch")
    }

    fun list(): List<String> = directory.listFiles().orEmpty()
        .filter { it.isFile && it.extension == "sketch" && valid.matches(it.nameWithoutExtension) }
        .sortedWith(compareByDescending<File> { it.lastModified() }.thenBy { it.name })
        .map { it.nameWithoutExtension }

    fun newId() = UUID.randomUUID().toString().replace("-", "")
    fun modified(id: String) = project(id).lastModified()

    fun dimensions(id: String): Pair<Int, Int> =
        DataInputStream(project(id).inputStream().buffered()).use(SketchCodec::readSize)

    private fun nameFile(id: String): File {
        require(valid.matches(id))
        return File(directory, "$id.name")
    }

    fun title(id: String): String = nameFile(id).takeIf { it.isFile && it.length() in 1..512 }
        ?.readText()?.takeIf(::validTitle) ?: if (id == LEGACY_PROJECT) "Sketch from 0.2"
        else "Untitled Artwork · " + id.takeLast(4).uppercase(java.util.Locale.ROOT)

    fun saveTitle(id: String, title: String) {
        require(validTitle(title) && project(id).isFile)
        writeAtomic(nameFile(id)) { it.write(title.toByteArray(Charsets.UTF_8)) }
    }

    fun uniqueTitle(base: String): String {
        val existing = list().mapTo(HashSet()) { title(it).lowercase(java.util.Locale.ROOT) }
        if (base.lowercase(java.util.Locale.ROOT) !in existing) return base
        var n = 2
        while (true) {
            val suffix = " $n"
            val candidate = base.take(64 - suffix.length).trimEnd().trimEnd { it.isHighSurrogate() } + suffix
            if (candidate.lowercase(java.util.Locale.ROOT) !in existing) return candidate
            n++
        }
    }

    fun duplicate(id: String): String {
        val copy = newId()
        val title = uniqueTitle(title(id).take(59).trimEnd().trimEnd { it.isHighSurrogate() } + " Copy")
        writeAtomic(project(copy)) { output -> project(id).inputStream().buffered().use { it.copyTo(output) } }
        try { saveTitle(copy, title) } catch (e: Exception) { delete(copy); throw e }
        if (preview(id).isFile && preview(id).lastModified() >= modified(id)) runCatching {
            savePreview(copy) { output -> preview(id).inputStream().buffered().use { it.copyTo(output) } }
        }
        runCatching { if (timelapseDir(id).isDirectory) timelapseDir(id).copyRecursively(timelapseDir(copy)) }
        return copy
    }

    /** The artwork's timelapse segments live here. */
    fun timelapseDir(id: String): File {
        require(valid.matches(id))
        return File(directory, "$id.timelapse")
    }

    fun delete(id: String) {
        runCatching { timelapseDir(id).deleteRecursively() }
        Files.delete(project(id).toPath())
        preview(id).delete()
        nameFile(id).delete()
    }

    companion object {
        fun validTitle(title: String) = title.length in 1..64 && title == title.trim() &&
            title.none { it.isISOControl() }
    }

    fun load(id: String): Sketch = read(project(id))

    fun loadVersioned(id: String): Pair<Sketch, ByteArray> {
        val digest = MessageDigest.getInstance("SHA-256")
        val sketch = DataInputStream(DigestInputStream(BufferedInputStream(project(id).inputStream()), digest))
            .use(SketchCodec::read)
        return sketch to digest.digest()
    }

    fun save(id: String, sketch: Sketch) {
        saveInternal(id, sketch, null)
    }

    /** Returns the hash of exactly the committed file, suitable for the optional render cache. */
    fun saveVersioned(id: String, sketch: Sketch): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        saveInternal(id, sketch, digest)
        return digest.digest()
    }

    private fun saveInternal(id: String, sketch: Sketch, digest: MessageDigest?) {
        writeAtomic(project(id)) { output ->
            val stream = if (digest == null) output else DigestOutputStream(output, digest)
            val data = DataOutputStream(stream)
            SketchCodec.write(data, sketch)
            data.flush()
        }
    }

    fun preview(id: String): File {
        require(valid.matches(id))
        return File(directory, "$id.png")
    }

    fun savePreview(id: String, writer: (OutputStream) -> Unit) = writeAtomic(preview(id), writer)

    fun migrateLegacy(): Boolean {
        if (project(LEGACY_PROJECT).isFile) return false
        val original = File(files, "creatiq-sketch-v2")
        // AtomicFile's older recovery format may have kept the last good copy here.
        val legacy = File(files, "creatiq-sketch-v2.bak").takeIf { it.isFile } ?: original
        if (!legacy.isFile) return false
        save(LEGACY_PROJECT, read(legacy))
        project(LEGACY_PROJECT).setLastModified(legacy.lastModified())
        return true
    }

    private fun read(file: File) =
        DataInputStream(BufferedInputStream(file.inputStream())).use(SketchCodec::read)

    private fun writeAtomic(destination: File, writer: (OutputStream) -> Unit) {
        if (!directory.isDirectory) check(directory.mkdirs() || directory.isDirectory)
        val temporary = File.createTempFile("write-", ".tmp", directory)
        try {
            FileOutputStream(temporary).use { file ->
                val output = BufferedOutputStream(file)
                writer(output)
                output.flush()
                file.fd.sync()
            }
            Files.move(temporary.toPath(), destination.toPath(),
                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            temporary.delete()
        }
    }
}
