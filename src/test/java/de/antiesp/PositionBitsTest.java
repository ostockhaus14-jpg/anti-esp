package de.antiesp;

import static org.junit.jupiter.api.Assertions.*;

import java.util.BitSet;
import org.junit.jupiter.api.Test;

class PositionBitsTest {

    @Test
    void packsAndUnpacksChunkLocalCoordinates() {
        int packed = PositionBits.pack(15, 383, 0);

        assertEquals(15, PositionBits.localX(packed));
        assertEquals(0, PositionBits.localZ(packed));
        assertEquals(383, PositionBits.yOffset(packed));
    }

    @Test
    void rejectsCoordinatesOutsideAChunk() {
        assertThrows(IllegalArgumentException.class, () -> PositionBits.pack(16, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> PositionBits.pack(0, 0, -1));
        assertThrows(IllegalArgumentException.class, () -> PositionBits.pack(0, -1, 0));
        assertThrows(IllegalArgumentException.class,
                () -> PositionBits.pack(0, PositionBits.MAX_Y_OFFSET + 1, 0));
    }

    @Test
    void serializesLargePositionSetsWithoutLosingBits() {
        BitSet original = new BitSet();
        original.set(0);
        original.set(PositionBits.pack(15, 383, 15));
        original.set(98_303);

        BitSet restored = PositionBits.decode(PositionBits.encode(original));

        assertEquals(original, restored);
    }

    @Test
    void migratesLegacyArraysAndIgnoresInvalidNegativeValues() {
        BitSet migrated = PositionBits.fromLegacy(new int[]{
                0, 257, 257, -1, 98_303,
                PositionBits.MAX_PACKED_POSITION,
                PositionBits.MAX_PACKED_POSITION + 1,
                Integer.MAX_VALUE
        });

        assertTrue(migrated.get(0));
        assertTrue(migrated.get(257));
        assertTrue(migrated.get(98_303));
        assertTrue(migrated.get(PositionBits.MAX_PACKED_POSITION));
        assertFalse(migrated.get(PositionBits.MAX_PACKED_POSITION + 1));
        assertFalse(migrated.get(Integer.MAX_VALUE));
        assertEquals(4, migrated.cardinality());
    }

    @Test
    void boundsOversizedPersistedBitsetData() {
        byte[] oversized = new byte[PositionBits.MAX_BITSET_BYTES + 32];
        oversized[0] = 1;
        oversized[oversized.length - 1] = (byte) 0xFF;

        BitSet decoded = PositionBits.decode(oversized);

        assertTrue(decoded.get(0));
        assertEquals(1, decoded.cardinality());
        assertTrue(PositionBits.encode(decoded).length <= PositionBits.MAX_BITSET_BYTES);
    }

    @Test
    void emptyBitSetRoundTripsAsEmptyBytes() {
        assertEquals(0, PositionBits.encode(new BitSet()).length);
        assertTrue(PositionBits.decode(new byte[0]).isEmpty());
    }
}
