package com.dpsmpx.dpai.core.media

/** Распознавание HEIF и проверка контейнера одиночного изображения ISO BMFF. */
object Heif {
    const val AVIF = "image/avif"
    const val HEIC = "image/heic"
    const val HEIF = "image/heif"
    val mediaTypes: Set<String> = setOf(HEIC, HEIF)
    private val hevcImageBrands = setOf("heic", "heix", "heim", "heis")
    private val unsupportedBrands = setOf("msf1", "hevc", "hevx", "hevm", "hevs", "avis")

    fun matchesMime(detected: String, reported: String?): Boolean =
        detected == reported || (detected in mediaTypes && reported in mediaTypes)

    /** Предпочитаем HEIC для контейнера, объявляющего профиль одиночного изображения HEVC. */
    fun mediaType(bytes: ByteArray): String? = fileType(bytes)?.let { typeFromBrands(bytes, it) }

    fun isStillImage(bytes: ByteArray, mediaType: String): Boolean {
        val fileType = fileType(bytes) ?: return false
        if (typeFromBrands(bytes, fileType) != mediaType) return false
        var metadata: Box? = null
        var mediaData = false
        var at = fileType.end
        while (at < bytes.size) {
            val box = readBox(bytes, at, bytes.size) ?: return false
            when (box.type) {
                "ftyp", "moov" -> return false
                "meta" -> {
                    if (metadata != null) return false
                    metadata = box
                }
                "mdat" -> mediaData = mediaData || box.end > box.data
            }
            at = box.end
        }
        return metadata?.let { hasPrimaryImage(bytes, it, mediaData) } == true
    }

    private fun fileType(bytes: ByteArray): Box? = readBox(bytes, 0, bytes.size)?.takeIf {
        it.type == "ftyp" && it.end - it.data >= 12 && (it.end - it.data) % 4 == 0
    }

    private fun typeFromBrands(bytes: ByteArray, box: Box): String? {
        val major = tag(bytes, box.data)
        if (major in unsupportedBrands) return null
        var avif = major == "avif"
        var hevc = major in hevcImageBrands
        var type: String? = null
        for (at in box.data + 8 until box.end step 4) {
            val brand = tag(bytes, at)
            when {
                brand in unsupportedBrands -> return null
                brand == "avif" -> avif = true
                brand in hevcImageBrands -> {
                    hevc = true
                    type = HEIC
                }
                brand == "mif1" && type == null -> type = HEIF
            }
        }
        if (avif) return AVIF.takeUnless { hevc }
        return type
    }

    private fun hasPrimaryImage(bytes: ByteArray, metadata: Box, mediaData: Boolean): Boolean {
        if (metadata.end - metadata.data < 4 || readUInt(bytes, metadata.data, 4) != 0L) return false
        var primary = false
        var itemInfo = false
        var itemLocation = false
        var imageData = mediaData
        var at = metadata.data + 4
        while (at < metadata.end) {
            val box = readBox(bytes, at, metadata.end) ?: return false
            val size = box.end - box.data
            when (box.type) {
                "pitm" -> {
                    if (primary || size < 4) return false
                    val idLength = when (bytes[box.data].toInt()) {
                        0 -> 2
                        1 -> 4
                        else -> return false
                    }
                    if (size != 4 + idLength || readUInt(bytes, box.data + 4, idLength) == 0L) return false
                    primary = true
                }
                "iinf" -> itemInfo = size > 6
                "iloc" -> itemLocation = size > 8
                "idat" -> imageData = imageData || size > 0
            }
            at = box.end
        }
        return primary && itemInfo && itemLocation && imageData
    }

    private data class Box(val type: String, val data: Int, val end: Int)

    private fun readBox(bytes: ByteArray, at: Int, limit: Int): Box? {
        val available = limit - at
        if (available < 8) return null
        val size32 = readUInt(bytes, at, 4)
        val header = if (size32 == 1L) 16 else 8
        val size = when (size32) {
            0L -> available.toLong()
            1L -> {
                if (available < header || readUInt(bytes, at + 8, 4) != 0L) return null
                readUInt(bytes, at + 12, 4)
            }
            else -> size32
        }
        if (size < header || size > available) return null
        return Box(tag(bytes, at + 4), at + header, at + size.toInt())
    }

    private fun tag(bytes: ByteArray, at: Int): String = String(bytes, at, 4, Charsets.US_ASCII)

    private fun readUInt(bytes: ByteArray, at: Int, length: Int): Long {
        var value = 0L
        for (i in at until at + length) value = (value shl 8) or (bytes[i].toLong() and 255L)
        return value
    }
}
