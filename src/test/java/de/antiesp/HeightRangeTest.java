package de.antiesp;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class HeightRangeTest {
    @Test
    void netherRoofDoesNotExpandAncientDebrisRange() {
        HeightRange range = HeightRange.resolve(0, 128, 127, 4, 8, 32);
        assertNotNull(range);
        assertEquals(8, range.minInclusive());
        assertEquals(33, range.maxExclusive());
    }

    @Test
    void automaticOverworldRangePreservesSurfaceBoundedBehaviour() {
        HeightRange range = HeightRange.resolve(-64, 320, 75, 3,
                HeightRange.AUTO, HeightRange.AUTO);
        assertNotNull(range);
        assertEquals(-61, range.minInclusive());
        assertEquals(72, range.maxExclusive());
    }

    @Test
    void endRangeCanBeLimitedToIslandHeight() {
        HeightRange range = HeightRange.resolve(0, 256, 64, 3, 10, HeightRange.AUTO);
        assertNotNull(range);
        assertEquals(10, range.minInclusive());
        assertEquals(61, range.maxExclusive());
    }

    @Test
    void configuredBoundsAreClampedToTerrainAndWorld() {
        HeightRange range = HeightRange.resolve(-64, 320, 70, 4, -100, 400);
        assertNotNull(range);
        assertEquals(-60, range.minInclusive());
        assertEquals(66, range.maxExclusive());
    }

    @Test
    void returnsNullWhenConfiguredRangeDoesNotFit() {
        assertNull(HeightRange.resolve(0, 128, 30, 4, 40, 50));
    }
}

class WeightedPaletteTest {
    @Test
    void weightedRollsAreAllocatedToConfiguredWeights() {
        WeightedPalette<String> palette = new WeightedPalette<>();
        palette.add("ordinary", 1);
        palette.add("ancient_debris", 20);
        assertEquals("ordinary", palette.atWeight(0));
        for (int roll = 1; roll <= 20; roll++) {
            assertEquals("ancient_debris", palette.atWeight(roll));
        }
    }

    @Test
    void zeroWeightDisablesAnEntry() {
        WeightedPalette<String> palette = new WeightedPalette<>();
        palette.add("disabled", 0);
        palette.add("active", 1);
        assertEquals("active", palette.atWeight(0));
    }

    @Test
    void rejectsNegativeWeightsAndInvalidRolls() {
        WeightedPalette<String> palette = new WeightedPalette<>();
        assertThrows(IllegalArgumentException.class, () -> palette.add("bad", -1));
        palette.add("valid", 1);
        assertThrows(IllegalArgumentException.class, () -> palette.atWeight(-1));
        assertThrows(IllegalArgumentException.class, () -> palette.atWeight(1));
    }

    @Test
    void emptyPaletteCannotChooseAnEntry() {
        WeightedPalette<String> palette = new WeightedPalette<>();
        assertTrue(palette.isEmpty());
        assertThrows(IllegalStateException.class, () -> palette.choose(new java.util.Random(1)));
    }
}
