package com.creatiq.penprobe

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.Base64

internal const val MAX_CUSTOM_BRUSHES = 48
internal const val MAX_BRUSH_NAME = 32

/** Values are percentages of the immutable base tip behavior, stored on each stroke. */
internal data class BrushRecipe(val grain: Int = 100, val spacing: Int = 100, val pressure: Int = 100,
                                /** A Brush Studio brush built on a library brush: everything about how it paints. */
                                val custom: LibraryBrush? = null) {
    fun valid() = grain in 25..175 && spacing in 50..160 && pressure in 0..150 && custom?.valid() != false
    /** The library definition this stroke paints with, if any. */
    fun def(tip: BrushTip): LibraryBrush? = custom ?: tip.def
    /** Whether pen pressure is kept on each point (grain levels, or flow that follows pressure). */
    fun usesForce(tip: BrushTip) = tip.hasGrain || (def(tip)?.pressureFlow ?: 0f) > 0f
    fun reach(tip: BrushTip) = custom?.reach ?: tip.reach
    fun width(base: BrushTip, force: Float): Float {
        custom?.let { return it.width(force) }
        val native = base.pressureWidth(force)
        if (pressure == 100) return native
        val full = base.pressureWidth(1f)
        return (full + (native - full) * pressure / 100f).coerceAtLeast(.035f)
    }
    fun grainForce(raw: Float): Float =
        if (pressure == 100) raw else (1f - (1f - raw) * pressure / 100f).coerceIn(0f, 1f)

    companion object { val BASE = BrushRecipe() }
}

internal data class NamedBrush(val name: String, val base: BrushTip, val recipe: BrushRecipe) {
    /** A classic tip with grain/spacing/pressure, or a library brush (optionally fully edited). */
    fun valid() = validBrushName(name) && recipe.valid() &&
        (if (recipe.custom != null) base.def != null else base in BrushTip.choices || base.def != null)
}

internal fun writeNamedBrushBody(out: DataOutputStream, brush: NamedBrush) {
    out.writeByte(brush.base.id)
    out.writeByte(brush.recipe.grain)
    out.writeByte(brush.recipe.spacing)
    out.writeByte(brush.recipe.pressure)
    out.writeBoolean(brush.recipe.custom != null)
    brush.recipe.custom?.write(out)
}

internal fun readNamedBrushBody(input: DataInputStream, name: String, withCustom: Boolean): NamedBrush {
    val base = requireNotNull(BrushTip.fromId(input.readUnsignedByte()))
    var recipe = BrushRecipe(input.readUnsignedByte(), input.readUnsignedByte(), input.readUnsignedByte())
    if (withCustom && input.readBoolean()) recipe = recipe.copy(custom = LibraryBrush.read(input))
    return NamedBrush(name, base, recipe).also { require(it.valid()) }
}

internal fun validBrushName(name: String) = name.length in 1..MAX_BRUSH_NAME && name == name.trim() &&
    name.none { it.isISOControl() }


/** Local catalog; separate from embedded stroke recipes and from future shareable files. */
internal object BrushCatalog {
    private const val MAGIC = 0x43514231
    private const val MAGIC_STUDIO = 0x43514232

    fun encode(brushes: List<NamedBrush>): String {
        require(brushes.size <= MAX_CUSTOM_BRUSHES)
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeInt(MAGIC_STUDIO)
            out.writeByte(brushes.size)
            for (brush in brushes) {
                require(brush.valid())
                out.writeUTF(brush.name)
                writeNamedBrushBody(out, brush)
            }
        }
        return Base64.getEncoder().encodeToString(bytes.toByteArray())
    }

    fun decode(encoded: String?): List<NamedBrush> {
        if (encoded.isNullOrEmpty()) return emptyList()
        return runCatching {
            require(encoded.length <= 24000)
            DataInputStream(Base64.getDecoder().decode(encoded).inputStream()).use { input ->
                val magic = input.readInt()
                require(magic == MAGIC || magic == MAGIC_STUDIO)
                val count = input.readUnsignedByte()
                require(count <= MAX_CUSTOM_BRUSHES)
                val list = ArrayList<NamedBrush>()
                repeat(count) {
                    val name = input.readUTF()
                    val brush = readNamedBrushBody(input, name, magic == MAGIC_STUDIO)
                    require(list.none { it.name.equals(name, ignoreCase = true) })
                    list.add(brush)
                }
                require(input.read() == -1)
                list
            }
        }.getOrDefault(emptyList())
    }
}
