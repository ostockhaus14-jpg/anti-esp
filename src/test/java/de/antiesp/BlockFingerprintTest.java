package de.antiesp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import org.junit.jupiter.api.Test;

class BlockFingerprintTest {

    @Test
    void identicalBlockSequencesProduceIdenticalFingerprints() {
        assertEquals(fingerprint(1, 100, 2, 200, 3, 300),
                fingerprint(1, 100, 2, 200, 3, 300));
    }

    @Test
    void changedMaterialChangesFingerprint() {
        assertNotEquals(fingerprint(1, 100, 2, 200),
                fingerprint(1, 100, 4, 200));
    }

    @Test
    void changedBlockDataChangesFingerprint() {
        assertNotEquals(fingerprint(1, 100, 2, 200),
                fingerprint(1, 100, 2, 201));
    }

    @Test
    void blockOrderChangesFingerprint() {
        assertNotEquals(fingerprint(1, 100, 2, 200),
                fingerprint(2, 200, 1, 100));
    }

    private long fingerprint(int... stateParts) {
        long result = BlockFingerprint.OFFSET_BASIS;
        for (int index = 0; index < stateParts.length; index += 2) {
            result = BlockFingerprint.append(result, stateParts[index], stateParts[index + 1]);
        }
        return result;
    }
}
