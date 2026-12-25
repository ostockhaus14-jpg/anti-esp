# AntiESP 1.1.0

Paper plugin for Paper 1.21.10 and Java 25. Current release: **1.1.0**. AntiESP sends selected fake block states to a player's client; the real server world is never modified by fake-block generation.

## Build

```bash
mvn clean verify
```

The plugin is created at `target/AntiESP.jar`. GitHub Actions runs the same build and regression tests on pushes and pull requests to `main`, checks the JAR contents, and uploads the JAR as an artifact.

## Install

1. Copy `AntiESP.jar` into the server's `plugins` directory.
2. Start the server once to create `plugins/AntiESP/config.yml`.
3. Review the world and block settings, then restart or run `/antiesp reload`.

## Commands and permissions

- `/antiesp stats` — shows cached chunks, active fakes, per-player reveals, and queue sizes.
- `/antiesp reload` — restores real client block states and reloads the configuration.
- `antiesp.admin` — command permission (default: operators).
- `antiesp.bypass` — restores real block states for the player (default: nobody).

## Configuration

- Older `config.yml` files are upgraded additively: new default keys are inserted, while existing values and the custom `blocks` list are retained.
- Each world supports `enabled`, `cover`, `clusters`, `min-y`, `max-y`, `cluster-size-min`, `cluster-size-max`, and optional `block-weights`.
- `min-y: -9999` uses the world's lower bound plus the cover distance. `max-y: -9999` uses the terrain surface. The Nether defaults to Y=8..32 because the bedrock roof otherwise makes surface-based random Y selection cover almost the entire dimension instead of the Ancient Debris layer.
- `worlds.nether.block-weights.ANCIENT_DEBRIS: 20` makes Ancient Debris twenty times as likely to be selected as one material with weight 1. The material still must appear in the global `blocks` list. A weight of 0 disables that material in that world.
- A cover radius of 3 checks a 7×7×7 volume (343 blocks); radius 4 checks 9×9×9 (729 blocks). Every block in this volume must be loaded and opaque. Raising cover increases concealment but reduces valid locations and costs more CPU.
- `cluster-size-min/max` controls how many candidate positions each cluster tries. `clusters` controls the number of clusters per chunk.

## Performance settings

- `performance.max-millis-per-tick` is the shared AntiESP work budget on the main server thread, not a budget per chunk. At 20 TPS a tick is 50 ms; 2 ms allows AntiESP to use up to 4% of that time window. Increasing it drains chunk and verification queues faster but can increase MSPT and lag. Decreasing it reduces per-tick work but makes fake generation and verification take longer.
- `performance.generation-task-micros-per-tick` caps one chunk-generation task's slice. Higher values can finish that chunk sooner, while lower values spread its work across more ticks. The shared tick budget still applies.
- `performance.verification-task-micros-per-tick` controls the equivalent slice for background integrity checks.
- `performance.verify-chunks-per-tick` controls how many new chunk verifications are started per tick. Zero disables periodic verification.
- `performance.verify-interval-ticks` controls the delay between completed verification passes (200 ticks is about 10 seconds at 20 TPS).
- `performance.player-reveal-interval-ticks` controls how often player proximity is checked (5 ticks is about 0.25 seconds at 20 TPS).
- `reveal-distance` controls the per-player reveal radius; `build-distance` controls how far a tracked block change can invalidate fakes.

## Behaviour and safety

- Approaching a fake reveals the real block only to that player. Other players keep their own view until they approach it or the real world changes nearby.
- Per-player discovery is held in the active chunk cache. It can reset after that player's chunk view is unloaded and later sent again.
- A nearby block placement, break, or other tracked world change removes affected fakes for all viewers. This is intentionally conservative.
- Block-change detection includes common player, fluid, explosion, growth, entity, and piston changes. The periodic verifier also compares a fingerprint of every block state in each fake's full cover volume. Silent third-party edits are therefore detected even when the replacement block remains opaque, and the affected fake is removed for all viewers.
- Candidate host blocks are listed in `FakeManager`. Blocks placed or moved after the plugin starts are recorded per chunk and excluded. Existing player builds from before installation cannot be reliably distinguished from natural terrain and may still be considered.
- The fake-block palette accepts block materials that also have an item form. It can include creative-only blocks such as spawners; the plugin never changes the server-side block or inventory.
- Legacy integer-array markers are migrated to compact bitsets when a chunk is next processed. Oversized/corrupt marker data is bounded during decoding.
- Fake blocks are only client-side block states. Fake tile-entity blocks do not contain real inventories or server-side block entities.

## Performance settings

- `performance.max-millis-per-tick` limits the time spent on queued changes and background work. Chunk generation, change scans, and verification continue incrementally over later ticks.
- `performance.verify-chunks-per-tick` controls how many new chunk verifications are started per tick; set it to `0` to disable periodic verification.
- `performance.verify-interval-ticks` controls the delay between completed verification passes.
- `reveal-distance` controls the per-player reveal radius.
- `build-distance` controls how far a tracked block change can invalidate fakes.
- Generation uses each dimension's configured height range and a weighted material palette. New material entries default to weight 1 unless a global or world-specific weight overrides it.

## Known limitations

- CI also starts a real Paper 1.21.10 server, verifies that AntiESP enables and creates its default config, then runs `/antiesp stats` and `/antiesp reload`. This smoke test does not simulate connected players, chunk movement, piston movement, or actual fake-block discovery in gameplay.
- World edits performed by third-party plugins without Bukkit block events are detected by the next verification pass if they change a block state inside a fake's cover volume. The first verification starts one tick after generation; later passes use `performance.verify-interval-ticks` (default: 200 ticks / 10 seconds). Detection is polling-based, not instantaneous: a silent edit that is reverted before the verifier reads it cannot be observed.
- CI validates range calculation, weighted material selection, plugin startup on Paper 1.21.10, and additive config migration. It still does not automate a full in-game ESP session across all three dimensions.
