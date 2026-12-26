# AntiESP 1.2.0

Paper plugin for Paper 1.21.10 and Java 25. AntiESP sends selected fake block states to a player's client; the real server world is never modified by fake-block generation.

## Build

```bash
mvn clean verify
```

The plugin is created at `target/AntiESP.jar`. GitHub Actions compiles it with Java 25, runs unit tests, checks JAR contents, starts a Paper 1.21.10 server, and uploads the JAR.

## Install

1. Copy `AntiESP.jar` into the server's `plugins` directory.
2. Start the server once to create `plugins/AntiESP/config.yml`.
3. Review the world and block settings, then restart or run `/antiesp reload`.

Older configurations are upgraded additively. Missing defaults and their explanatory comments are inserted while existing custom values, comments, unknown custom keys, and the `blocks` list are retained.

## Commands and permissions

- `/antiesp stats` — shows cached chunks, active fakes, per-player reveals, and queue sizes.
- `/antiesp reload` — restores real client block states and reloads the configuration.
- `antiesp.admin` — command permission (default: operators).
- `antiesp.bypass` — restores real block states for the player (default: nobody).

## World settings

Every dimension has independent settings:

- `enabled` activates AntiESP in that dimension.
- `cover` is the minimum solid protection around a fake. A value of 3 checks a 7×7×7 cube (343 blocks); 4 checks 9×9×9 (729 blocks). Every block in this cube must be loaded and opaque. A larger value makes valid positions rarer and increases work, but keeps fakes farther from caves and open areas.
- `clusters` is the number of placement clusters attempted per chunk. More clusters can create more fakes, but require more generation time.
- `cluster-size-min` and `cluster-size-max` set how many candidate positions each cluster tries.
- `min-y` and `max-y` restrict the vertical range. The special value `-9999` means automatic: minimum is world minimum plus `cover`; maximum follows the terrain surface in that column. Explicit `max-y` is inclusive.
- `block-weights` changes the relative chance of a fake material. Weight 20 means twenty times the selection chance of a material with weight 1. Weight 0 disables that material in that dimension. The material must still be in the global `blocks` list.

### Nether and Ancient Debris

The old height selection used the highest block in a column. In the Nether, bedrock at the roof can make that height almost the full dimension height, so random candidates were spread far above the Ancient Debris area. Version 1.1.0 defaults Nether candidates to Y=8..32.

Add `ANCIENT_DEBRIS` to `blocks`. The Nether config already gives it weight 20, so it is selected twenty times as often as any one ordinary weight-1 material. The actual probability still depends on how many other materials are in the list and how many candidate locations pass the cover check.

### The End

The End uses its own height range and cluster settings. Generation still requires END_STONE at the candidate position and a fully opaque cover volume. Chunks outside an End island, or areas with too little solid End Stone, naturally produce few or no fakes.

## Performance settings

- `performance.max-millis-per-tick` is the shared AntiESP work budget on the main server thread, not a budget per chunk. At 20 TPS, one tick is 50 ms; a 2 ms setting allows AntiESP to use up to 4% of that time window. Increasing it drains chunk, change, reveal, and verification work faster, but can increase MSPT and lag. Decreasing it reduces per-tick work but makes fake generation and checks take longer.
- `performance.generation-task-micros-per-tick` caps one chunk-generation task's time slice. Higher values can finish a chunk sooner; lower values distribute the work over more ticks. The shared tick budget still applies.
- `performance.verification-task-micros-per-tick` sets the equivalent time slice for integrity checks. Higher values clear the checking queue faster but can create larger CPU bursts.
- During one verification slice, overlapping cover volumes reuse already computed block fingerprints. The temporary cache is discarded at the end of the slice, avoiding repeated work without retaining stale block data across ticks.
- `performance.verify-chunks-per-tick` controls how many new chunk verifications are started per tick. Zero disables periodic verification; higher values increase background work.
- `performance.verify-interval-ticks` controls how often a chunk is checked again after a completed pass. 200 ticks is about 10 seconds at 20 TPS.
- `performance.player-reveal-interval-ticks` controls how often player proximity is checked. 5 ticks is about 0.25 seconds at 20 TPS. Lower values reveal nearby fakes sooner but require more checks.
- `reveal-distance` controls how close a player must get before a fake is revealed to them.
- `build-distance` controls how far a tracked block change can invalidate nearby fakes for everyone.
- `reveal-on-interaction` sends the real block to the interacting player immediately when a fake is clicked or damaged. This prevents a stale fake from remaining as a ghost block after a probe action.
- This is not a guarantee of complete undetectability. A modified client can still notice that the server corrected a fake block; no client-side fake-block system can make that correction unobservable.

## Behaviour and safety

- Approaching a fake reveals the real block only to that player. Other players keep their own view until they approach it or the real world changes nearby.
- Per-player discovery is held in the active chunk cache. It can reset after that player's chunk view is unloaded and later sent again.
- A nearby block placement, break, or other tracked world change removes affected fakes for all viewers. This is intentionally conservative.
- Block-change detection includes common player, fluid, explosion, growth, entity, and piston changes. The periodic verifier also compares a fingerprint of every block state in each fake's full cover volume. Silent third-party edits are therefore detected even when the replacement block remains opaque.
- Candidate host blocks are listed in `FakeManager`. Blocks placed or moved after the plugin starts are recorded per chunk and excluded. Existing player builds from before installation cannot be reliably distinguished from natural terrain and may still be considered.
- Fake tile-entity blocks do not contain real inventories or server-side block entity data.

## Known limitations

- Third-party world edits without Bukkit block events are detected by the next verification pass if they change a block inside a fake's cover volume. Detection is polling-based, not instantaneous; an edit reverted before the verifier reads it cannot be observed.
- CI tests height range calculations, weighted selection, plugin startup on Paper 1.21.10, and additive config migration. It does not automate a full in-game ESP session with a connected player in all three dimensions.
