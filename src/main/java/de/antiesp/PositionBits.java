package de.antiesp;

import java.util.Arrays;
import java.util.BitSet;

/** Compacte, rueckwaertskompatible Speicherung von Chunk-Blockpositionen. */
final class PositionBits {
    // Paper/Minecraft world heights are far below this bound. The cap also
    // prevents corrupted legacy PDC values from allocating enormous BitSets.
    static final int MAX_Y_OFFSET = 4095;
    static final int MAX_PACKED_POSITION = (MAX_Y_OFFSET << 8) | 255;
    static final int MAX_BITSET_BYTES = (MAX_PACKED_POSITION >>> 3) + 1;
    static final int MAX_LEGACY_ENTRIES = MAX_PACKED_POSITION + 1;

    private PositionBits() {}

    static int pack(int localX, int yOffset, int localZ) {
        if (localX < 0 || localX > 15 || localZ < 0 || localZ > 15
                || yOffset < 0 || yOffset > MAX_Y_OFFSET) {
            throw new IllegalArgumentException("Invalid local block coordinates");
        }
        return (yOffset << 8) | (localZ << 4) | localX;
    }

    static int localX(int packed) {
        return packed & 15;
    }

    static int localZ(int packed) {
        return (packed >>> 4) & 15;
    }

    static int yOffset(int packed) {
        return packed >>> 8;
    }

    static BitSet decode(byte[] bytes) {
        if (bytes == null || bytes.length == 0) return new BitSet();

        // PDC data is persisted in world files. Never trust its size if a chunk
        // was edited by another plugin or became corrupted.
        int length = Math.min(bytes.length, MAX_BITSET_BYTES);
        return BitSet.valueOf(length == bytes.length
                ? bytes : Arrays.copyOf(bytes, length));
    }

    static byte[] encode(BitSet bits) {
        if (bits == null || bits.isEmpty()) return new byte[0];
        byte[] encoded = bits.toByteArray();
        return encoded.length <= MAX_BITSET_BYTES
                ? encoded : Arrays.copyOf(encoded, MAX_BITSET_BYTES);
    }

    static BitSet fromLegacy(int[] positions) {
        BitSet bits = new BitSet();
        if (positions == null) return bits;
        // There cannot be more unique valid positions than the packed range.
        // Ignore excess entries to bound migration time if legacy data is malformed.
        int limit = Math.min(positions.length, MAX_LEGACY_ENTRIES);
        for (int i = 0; i < limit; i++) {
            int position = positions[i];
            if (position >= 0 && position <= MAX_PACKED_POSITION) bits.set(position);
        }
        return bits;
    }
}
