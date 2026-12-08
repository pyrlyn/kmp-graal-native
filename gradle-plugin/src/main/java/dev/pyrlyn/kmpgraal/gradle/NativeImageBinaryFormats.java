package dev.pyrlyn.kmpgraal.gradle;

import java.util.Locale;

/** Named magic-number constants for native executable formats. */
public final class NativeImageBinaryFormats {
    public static final int ELF_MAGIC = 0x7F454C46;
    public static final int MACHO_MAGIC_32 = 0xFEEDFACE;
    public static final int MACHO_CIGAM_32 = 0xCEFAEDFE;
    public static final int MACHO_MAGIC_64 = 0xFEEDFACF;
    public static final int MACHO_CIGAM_64 = 0xCFFAEDFE;
    public static final int MACHO_FAT_MAGIC = 0xCAFEBABE;
    public static final int MACHO_FAT_CIGAM = 0xBEBAFECA;
    public static final int MACHO_FAT_MAGIC_64 = 0xCAFEBABF;
    public static final int MACHO_FAT_CIGAM_64 = 0xBFBAFECA;
    /** IMAGE_DOS_SIGNATURE: ASCII {@code MZ} as a little-endian unsigned short. */
    public static final int PE_DOS_MAGIC = 0x5A4D;

    public static final String FORMAT_ELF = "ELF";
    public static final String FORMAT_MACHO = "Mach-O";
    public static final String FORMAT_PE = "PE";

    private NativeImageBinaryFormats() {}

    public static int readBigEndianInt(byte[] header, int offset) {
        return ((header[offset] & 0xFF) << 24)
            | ((header[offset + 1] & 0xFF) << 16)
            | ((header[offset + 2] & 0xFF) << 8)
            | (header[offset + 3] & 0xFF);
    }

    public static int readLittleEndianUShort(byte[] header, int offset) {
        return (header[offset] & 0xFF) | ((header[offset + 1] & 0xFF) << 8);
    }

    /** Classify a file header, or {@code null} if it matches no supported executable magic. */
    public static String detectFormat(byte[] header) {
        if (header.length >= 4) {
            int be = readBigEndianInt(header, 0);
            if (be == ELF_MAGIC) return FORMAT_ELF;
            if (be == MACHO_MAGIC_32 || be == MACHO_CIGAM_32
                || be == MACHO_MAGIC_64 || be == MACHO_CIGAM_64
                || be == MACHO_FAT_MAGIC || be == MACHO_FAT_CIGAM
                || be == MACHO_FAT_MAGIC_64 || be == MACHO_FAT_CIGAM_64) {
                return FORMAT_MACHO;
            }
        }
        if (header.length >= 2 && readLittleEndianUShort(header, 0) == PE_DOS_MAGIC) {
            return FORMAT_PE;
        }
        return null;
    }

    public static String expectedFormatForHost(String osName) {
        String os = osName.toLowerCase(Locale.ROOT);
        if (os.contains("linux")) return FORMAT_ELF;
        if (os.contains("mac")) return FORMAT_MACHO;
        if (os.contains("windows")) return FORMAT_PE;
        throw new IllegalArgumentException("Unsupported operating system for release verification: " + osName);
    }
}
