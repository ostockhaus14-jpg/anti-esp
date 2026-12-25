# AntiESP

Paper plugin for Paper 1.21.10 and Java 25. AntiESP sends selected fake block states to a player's client; the real server world is never modified by fake-block generation.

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
- `clusters` controls candidate generation per chunk. Very high values are capped to protect server performance.

## Known limitations

- CI also starts a real Paper 1.21.10 server, verifies that AntiESP enables and creates its default config, then runs `/antiesp stats` and `/antiesp reload`. This smoke test does not simulate connected players, chunk movement, piston movement, or actual fake-block discovery in gameplay.
- World edits performed by third-party plugins without Bukkit block events are detected by the next verification pass if they change a block state inside a fake's cover volume. The first verification starts one tick after generation; later passes use `performance.verify-interval-ticks` (default: 200 ticks / 10 seconds). Detection is polling-based, not instantaneous: a silent edit that is reverted before the verifier reads it cannot be observed.
