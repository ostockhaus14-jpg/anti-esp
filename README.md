# AntiESP

Paper plugin for Paper 1.21.10 and Java 25. AntiESP sends selected fake block states to a player's client; the real server world and inventories are not changed by fake generation.

## Build

```bash
mvn clean verify
```

The plugin is created at `target/AntiESP.jar`. The GitHub Actions workflow runs the same build and regression tests on pushes and pull requests to `main`, then uploads the JAR as an artifact.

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
- A nearby block placement, break, or other tracked world change removes affected fakes for all viewers. This is intentionally conservative.
- Block-change detection includes common player, fluid, explosion, growth, entity, and piston changes. The periodic verifier is a secondary safety net, not a substitute for tracking every possible third-party world edit.
- Candidate host blocks are listed in `FakeManager`. Blocks placed or moved after the plugin starts are recorded per chunk and excluded. Existing player builds from before installation cannot be reliably distinguished from natural terrain and may still be considered.
- The fake-block palette accepts block materials that also have an item form. It can include creative-only blocks such as spawners; the plugin never changes the server-side block or inventory.
- Legacy integer-array markers are migrated to compact bitsets when a chunk is next processed.
- Fake blocks are only client-side block states. Fake tile-entity blocks do not contain real inventories or server-side block entities.

## Performance settings

- `performance.max-millis-per-tick` limits the time spent on queued changes and background work.
- `performance.verify-chunks-per-tick` controls how many new chunk verifications are started per tick; set it to `0` to disable periodic verification.
- `performance.verify-interval-ticks` controls the delay between completed verification passes.
- `clusters` controls candidate generation per chunk. Very high values are capped to protect server performance.
