package dev.pyrlyn.kmpgraal.gradle

import java.util.Locale

/** Named magic-number constants for native executable formats. */
object NativeImageBinaryFormats {
    const val ELF_MAGIC: Int = 0x7F454C46
    const val MACHO_MAGIC_32: Int = 0xFEEDFACE.toInt()
    const val MACHO_CIGAM_32: Int = 0xCEFAEDFE.toInt()
    const val MACHO_MAGIC_64: Int = 0xFEEDFACF.toInt()
    const val MACHO_CIGAM_64: Int = 0xCFFAEDFE.toInt()
    const val MACHO_FAT_MAGIC: Int = 0xCAFEBABE.toInt()
    const val MACHO_FAT_CIGAM: Int = 0xBEBAFECA.toInt()
    const val MACHO_FAT_MAGIC_64: Int = 0xCAFEBABF.toInt()
    const val MACHO_FAT_CIGAM_64: Int = 0xBFBAFECA.toInt()

    /** IMAGE_DOS_SIGNATURE: ASCII `MZ` as a little-endian unsigned short. */
    const val PE_DOS_MAGIC: Int = 0x5A4D

    const val FORMAT_ELF: String = "ELF"
    const val FORMAT_MACHO: String = "Mach-O"
    const val FORMAT_PE: String = "PE"

    @JvmStatic
    fun readBigEndianInt(header: ByteArray, offset: Int): Int =
        ((header[offset].toInt() and 0xFF) shl 24) or
            ((header[offset + 1].toInt() and 0xFF) shl 16) or
            ((header[offset + 2].toInt() and 0xFF) shl 8) or
            (header[offset + 3].toInt() and 0xFF)

    @JvmStatic
    fun readLittleEndianUShort(header: ByteArray, offset: Int): Int =
        (header[offset].toInt() and 0xFF) or ((header[offset + 1].toInt() and 0xFF) shl 8)

    /** Classify a file header, or `null` if it matches no supported executable magic. */
    @JvmStatic
    fun detectFormat(header: ByteArray): String? {
        if (header.size >= 4) {
            val be = readBigEndianInt(header, 0)
            if (be == ELF_MAGIC) return FORMAT_ELF
            if (be == MACHO_MAGIC_32 || be == MACHO_CIGAM_32 ||
                be == MACHO_MAGIC_64 || be == MACHO_CIGAM_64 ||
                be == MACHO_FAT_MAGIC || be == MACHO_FAT_CIGAM ||
                be == MACHO_FAT_MAGIC_64 || be == MACHO_FAT_CIGAM_64
            ) {
                return FORMAT_MACHO
            }
        }
        if (header.size >= 2 && readLittleEndianUShort(header, 0) == PE_DOS_MAGIC) return FORMAT_PE
        return null
    }

    @JvmStatic
    fun expectedFormatForHost(osName: String): String {
        val os = osName.lowercase(Locale.ROOT)
        if (os.contains("linux")) return FORMAT_ELF
        if (os.contains("mac")) return FORMAT_MACHO
        if (os.contains("windows")) return FORMAT_PE
        throw IllegalArgumentException("Unsupported operating system for release verification: $osName")
    }
}
