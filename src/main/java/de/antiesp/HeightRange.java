package de.antiesp;

/**
 * Resolves the vertical candidate range. maxY is exclusive.
 * A configured Y bound is intersected with both the world and terrain bounds.
 */
record HeightRange(int minInclusive, int maxExclusive) {
    static final int AUTO = -9999;

    static HeightRange resolve(int worldMinHeight, int worldMaxHeight,
                               int surfaceY, int cover, int configuredMinY,
                               int configuredMaxY) {
        int naturalMin = worldMinHeight + cover;
        int min = configuredMinY == AUTO
                ? naturalMin : Math.max(naturalMin, configuredMinY);

        // Keep the candidate's full cover volume below the terrain surface.
        int surfaceMaxExclusive = Math.min(worldMaxHeight - cover, surfaceY - cover);
        int max = configuredMaxY == AUTO
                ? surfaceMaxExclusive
                : Math.min(surfaceMaxExclusive, configuredMaxY + 1);

        if (max <= min) return null;
        return new HeightRange(min, max);
    }
}
