package de.antiesp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import org.junit.jupiter.api.Test;

class BlockFingerprintTest {

    @Test
    void identicalBlockSequencesProduceIdenticalFingerprints() {
        assertEquals(fingerprint(1, "minecraft:stone", 2, "minecraft:deepslate"),
                fingerprint(1, "minecraft:stone", 2, "minecraft:deepslate"));
    }

    @Test
    void changedMaterialChangesFingerprint() {
        assertNotEquals(fingerprint(1, "minecraft:stone", 2, "minecraft:deepslate"),
                fingerprint(1, "minecraft:stone", 4, "minecraft:deepslate"));
    }

    @Test
    void changedBlockDataChangesFingerprint() {
        assertNotEquals(fingerprint(1, "minecraft:oak_log[axis=y]"),
                fingerprint(1, "minecraft:oak_log[axis=x]"));
    }

    @Test
    void blockOrderChangesFingerprint() {
        assertNotEquals(fingerprint(1, "minecraft:stone", 2, "minecraft:deepslate"),
                fingerprint(2, "minecraft:deepslate", 1, "minecraft:stone"));
    }

    private long fingerprint(Object... stateParts) {
        long result = BlockFingerprint.OFFSET_BASIS;
        for (int index = 0; index < stateParts.length; index += 2) {
            int materialOrdinal = (Integer) stateParts[index];
            String blockData = (String) stateParts[index + 1];
            result = BlockFingerprint.append(result,
                    BlockFingerprint.stateFingerprint(materialOrdinal, blockData));
        }
        return result;
    }
}
