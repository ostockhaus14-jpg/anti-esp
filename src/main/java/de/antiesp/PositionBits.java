package de.antiesp;

import java.util.BitSet;

/** Compacte, rueckwaertskompatible Speicherung von Chunk-Blockpositionen. */
final class PositionBits {
    // Paper/Minecraft world heights are far below this bound. The cap also
    // prevents corrupted legacy PDC values from allocating enormous BitSets.
    static final int MAX_Y_OFFSET = 4095;
    static final int MAX_PACKED_POSITION = (MAX_Y_OFFSET << 8) | 255;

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
        return bytes == null ? new BitSet() : BitSet.valueOf(bytes);
    }

    static byte[] encode(BitSet bits) {
        return bits == null ? new byte[0] : bits.toByteArray();
    }

    static BitSet fromLegacy(int[] positions) {
        BitSet bits = new BitSet();
        if (positions == null) return bits;
        for (int position : positions) {
            if (position >= 0 && position <= MAX_PACKED_POSITION) bits.set(position);
        }
        return bits;
    }
}
