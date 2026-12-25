# AntiESP

Paper plugin that sends client-side fake block states in selected underground areas. The real server world is not modified by fake-block generation.

## Requirements

- Paper 1.21.10
- Java 25

## Build

```bash
mvn clean verify
```

The resulting plugin is `target/AntiESP.jar`. GitHub Actions runs the same build on pushes and pull requests to `main` and uploads the JAR as a workflow artifact.

## Install

1. Copy `AntiESP.jar` into the server's `plugins` directory.
2. Start the server once to create `plugins/AntiESP/config.yml`.
3. Review the world and block settings, then restart or run `/antiesp reload`.

## Commands and permissions

- `/antiesp stats` — show cached chunks, fake blocks, and queued work.
- `/antiesp reload` — restore client-visible real block states and reload the configuration.
- `antiesp.admin` — permission for the command (default: operators).
- `antiesp.bypass` — do not send fake blocks to the player (default: nobody).

## Important configuration notes

- `secret` is generated on first start. Keep it stable to keep fake positions deterministic across restarts.
- Each enabled environment has its own `cover` and `clusters` values.
- The plugin enforces safe limits for distances, cover depth, cluster count, and per-tick work settings.
- Candidate host materials are listed in `FakeManager`. Blocks placed or moved after the plugin starts are recorded in chunk data and excluded. Existing player builds from before installation cannot be reliably distinguished from natural terrain and may still be selected if they are made from a host material and fully enclosed.
