package de.antiesp;

/**
 * Builds an ordered 64-bit fingerprint from the material and BlockData hash
 * of every block in a fake block's protected cover volume.
 */
final class BlockFingerprint {
    static final long OFFSET_BASIS = 0xcbf29ce484222325L;
    private static final long PRIME = 0x100000001b3L;

    private BlockFingerprint() {
    }

    static long append(long fingerprint, int materialOrdinal, int blockDataHash) {
        long signature = ((long) materialOrdinal << 32)
                | Integer.toUnsignedLong(blockDataHash);
        for (int i = 0; i < Long.BYTES; i++) {
            fingerprint ^= signature & 0xffL;
            fingerprint *= PRIME;
            signature >>>= Byte.SIZE;
        }
        return fingerprint;
    }
}
