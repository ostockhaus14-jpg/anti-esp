package de.antiesp;

/**
 * Builds an ordered 64-bit fingerprint from the material and canonical
 * BlockData string of every block in a fake block's protected cover volume.
 */
final class BlockFingerprint {
    static final long OFFSET_BASIS = 0xcbf29ce484222325L;
    private static final long PRIME = 0x100000001b3L;

    private BlockFingerprint() {
    }

    static long stateFingerprint(int materialOrdinal, String blockData) {
        long fingerprint = OFFSET_BASIS;
        fingerprint = appendInt(fingerprint, materialOrdinal);
        fingerprint = appendInt(fingerprint, blockData.length());
        for (int index = 0; index < blockData.length(); index++) {
            char value = blockData.charAt(index);
            fingerprint ^= value & 0xffL;
            fingerprint *= PRIME;
            fingerprint ^= (value >>> 8) & 0xffL;
            fingerprint *= PRIME;
        }
        return fingerprint;
    }

    static long append(long fingerprint, long stateFingerprint) {
        for (int index = 0; index < Long.BYTES; index++) {
            fingerprint ^= stateFingerprint & 0xffL;
            fingerprint *= PRIME;
            stateFingerprint >>>= Byte.SIZE;
        }
        return fingerprint;
    }

    private static long appendInt(long fingerprint, int value) {
        for (int index = 0; index < Integer.BYTES; index++) {
            fingerprint ^= value & 0xffL;
            fingerprint *= PRIME;
            value >>>= Byte.SIZE;
        }
        return fingerprint;
    }
}
