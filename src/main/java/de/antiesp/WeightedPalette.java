package de.antiesp;

import java.util.ArrayList;
import java.util.List;
import java.util.random.RandomGenerator;

/** A small weighted selector. Weight 20 gives an item twenty times the chance of weight 1. */
final class WeightedPalette<T> {
    private record Entry<T>(T value, int cumulativeWeight) {}

    private final List<Entry<T>> entries = new ArrayList<>();
    private int totalWeight;

    void add(T value, int weight) {
        if (weight < 0) throw new IllegalArgumentException("weight must not be negative");
        if (weight == 0) return;
        totalWeight = Math.addExact(totalWeight, weight);
        entries.add(new Entry<>(value, totalWeight));
    }

    boolean isEmpty() {
        return entries.isEmpty();
    }

    T choose(RandomGenerator random) {
        if (isEmpty()) throw new IllegalStateException("palette is empty");
        return atWeight(random.nextInt(totalWeight));
    }

    T atWeight(int roll) {
        if (roll < 0 || roll >= totalWeight) {
            throw new IllegalArgumentException("roll outside palette weight range");
        }
        for (Entry<T> entry : entries) {
            if (roll < entry.cumulativeWeight()) return entry.value();
        }
        throw new IllegalStateException("invalid weighted palette state");
    }
}
