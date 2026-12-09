package com.creatiq.penprobe

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.Base64

internal const val MAX_CUSTOM_BRUSHES = 24
internal const val MAX_BRUSH_NAME = 32

/** Values are percentages of the immutable base tip behavior, stored on each stroke. */
internal data class BrushRecipe(val grain: Int = 100, val spacing: Int = 100, val pressure: Int = 100) {
    fun valid() = grain in 25..175 && spacing in 50..160 && pressure in 0..150
    fun width(base: BrushTip, force: Float): Float {
        val native = base.pressureWidth(force)
        if (pressure == 100) return native
        val full = base.pressureWidth(1f)
        return (full + (native - full) * pressure / 100f).coerceAtLeast(.035f)
    }
    fun grainForce(raw: Float): Float =
        if (pressure == 100) raw else (1f - (1f - raw) * pressure / 100f).coerceIn(0f, 1f)

    companion object { val BASE = BrushRecipe() }
}

internal data class NamedBrush(val name: String, val base: BrushTip, val recipe: BrushRecipe)

internal fun validBrushName(name: String) = name.length in 1..MAX_BRUSH_NAME && name == name.trim() &&
    name.none { it.isISOControl() }


/** Local catalog; separate from embedded stroke recipes and from future shareable files. */
internal object BrushCatalog {
    private const val MAGIC = 0x43514231

    fun encode(brushes: List<NamedBrush>): String {
        require(brushes.size <= MAX_CUSTOM_BRUSHES)
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeInt(MAGIC)
            out.writeByte(brushes.size)
            for (brush in brushes) {
                require(validBrushName(brush.name) && brush.base in BrushTip.choices && brush.recipe.valid())
                out.writeUTF(brush.name)
                out.writeByte(brush.base.id)
                out.writeByte(brush.recipe.grain)
                out.writeByte(brush.recipe.spacing)
                out.writeByte(brush.recipe.pressure)
            }
        }
        return Base64.getEncoder().encodeToString(bytes.toByteArray())
    }

    fun decode(encoded: String?): List<NamedBrush> {
        if (encoded.isNullOrEmpty()) return emptyList()
        return runCatching {
            require(encoded.length <= 4800)
            DataInputStream(Base64.getDecoder().decode(encoded).inputStream()).use { input ->
                require(input.readInt() == MAGIC)
                val count = input.readUnsignedByte()
                require(count <= MAX_CUSTOM_BRUSHES)
                val list = ArrayList<NamedBrush>()
                repeat(count) {
                    val name = input.readUTF()
                    val base = requireNotNull(BrushTip.fromId(input.readUnsignedByte()))
                    val recipe = BrushRecipe(input.readUnsignedByte(), input.readUnsignedByte(), input.readUnsignedByte())
                    require(validBrushName(name) && list.none { it.name.equals(name, ignoreCase = true) } &&
                        base in BrushTip.choices && recipe.valid())
                    list.add(NamedBrush(name, base, recipe))
                }
                require(input.read() == -1)
                list
            }
        }.getOrDefault(emptyList())
    }
}
