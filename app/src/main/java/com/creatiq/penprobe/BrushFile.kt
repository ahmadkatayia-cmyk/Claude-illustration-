package com.creatiq.penprobe

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.util.zip.CRC32

internal object BrushFile {
    const val EXTENSION = "creatiqbrush"
    private const val MAGIC = 0x43514246 // CQBF
    private const val VERSION = 1
    internal const val MAX_BYTES = 256

    fun encode(brush: NamedBrush): ByteArray {
        require(validBrushName(brush.name) && brush.base in BrushTip.choices && brush.recipe.valid())
        val bytes = ByteArrayOutputStream()
        val out = DataOutputStream(bytes)
        out.writeInt(MAGIC)
        out.writeByte(VERSION)
        out.writeUTF(brush.name)
        out.writeByte(brush.base.id)
        out.writeByte(brush.recipe.grain)
        out.writeByte(brush.recipe.spacing)
        out.writeByte(brush.recipe.pressure)
        val checksum = CRC32().apply { update(bytes.toByteArray()) }.value
        out.writeInt(checksum.toInt())
        return bytes.toByteArray()
    }

    fun read(stream: InputStream): NamedBrush {
        val bytes = ByteArrayOutputStream()
        while (true) {
            val value = stream.read()
            if (value == -1) break
            require(bytes.size() < MAX_BYTES)
            bytes.write(value)
        }
        val all = bytes.toByteArray()
        require(all.size in 16..MAX_BYTES)
        val payload = all.size - 4
        val checksum = CRC32().apply { update(all, 0, payload) }.value.toInt()
        require(DataInputStream(all.inputStream(payload, 4)).readInt() == checksum)
        return DataInputStream(all.inputStream(0, payload)).use { input ->
            require(input.readInt() == MAGIC && input.readUnsignedByte() == VERSION)
            val name = input.readUTF()
            val base = requireNotNull(BrushTip.fromId(input.readUnsignedByte()))
            val recipe = BrushRecipe(input.readUnsignedByte(), input.readUnsignedByte(), input.readUnsignedByte())
            require(validBrushName(name) && base in BrushTip.choices && recipe.valid())
            require(input.read() == -1)
            NamedBrush(name, base, recipe)
        }
    }

    fun avoidCollision(brush: NamedBrush, existing: List<NamedBrush>): NamedBrush {
        val taken = existing.map { it.name } + BrushTip.choices.map { it.label }
        fun available(name: String) = taken.none { it.equals(name, ignoreCase = true) }
        if (available(brush.name)) return brush
        var n = 2
        while (true) {
            val suffix = " (" + n + ")"
            val name = brush.name.take(MAX_BRUSH_NAME - suffix.length).trimEnd()
            val candidate = name + suffix
            if (available(candidate)) return brush.copy(name = candidate)
            n++
        }
    }

    fun suggestedName(brush: NamedBrush): String {
        val stem = brush.name.map { if (it in "\\/:*?\u0022<>|" || it.isISOControl()) '_' else it }
            .joinToString("").trim().trim('.').trim()
        return (stem.ifBlank { "Creatiq brush" }) + "." + EXTENSION
    }
}
