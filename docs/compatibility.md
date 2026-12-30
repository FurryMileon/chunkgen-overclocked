# Compatibility

Use Fabric for Minecraft 26.4.1 with Java 25 and C2ME .175. ScalableLux .11 is optional. The native helpers build for x86-64 Linux and Windows. Other platforms can run the Java code.

`/chunkgen status` lists active, disabled and suspended groups. Placement and climate stay active with foreign hooks whose original order, arguments and return handling can be preserved; the command names those mods. Unproven changes still disable the affected shortcuts. You can also set a group to `false` in `config/chunkgen_overclocked.properties` and restart.

## World generation

- C2ME's `useDensityFunctionCompiler` setting controls generated density loops. `default` leaves small graphs alone, `true` requests compilation in every dimension and `false` turns it off.
- TerraBlender uses separate region caches for each worker. Lithostitched can reuse a sampled density volume within one chunk. Repurposed Structures gets a separate processor list for each template placement.
- Lithium keeps its block counts and random-tick index. ScalableLux inherits sky light across omitted air sections on reload.
- WorldWeaver 26.401.4 keeps its structure shaping and surface rules with the terrain optimizations enabled. BetterEnd 26.401.4 saves pillar heights one write at a time when `betterend.world-state` is enabled.
- A foreign precipitation rule still runs at each position in the snow-and-freeze feature. The snow scan stays enabled; the whole-chunk skip only applies to unmodified precipitation.
- With a foreign holder lookup, the scheduler reuses a neighborhood only when both generation stages have all of its holders pinned. Map lookups that are needed still take the original path.

## Known problems

Some Fabrolia versions can warn that FastUtil's `Object2LongOpenHashMap` loaded too early, even without Chunkgen Overclocked. The 142-mod pack can also log out-of-range reads near a Terralith village.

## Building and checking

Run `./gradlew build` with Java 25, CMake, Clang, LLVM and lld. `tools/parity.sh OUTPUT` compares terrain, features, lighting and reloads. Set `C2ME_RIG` to the C2ME test rig directory with an accepted Minecraft EULA. Set `LANE` only if you want to use a launcher that takes a profile name followed by the command. Give each check a fresh output directory.

Use `tools/first-start.py OUTPUT --server FABRIC_SERVER --jar RELEASE_JAR` to generate and save 289 chunks and check them after a restart. Set `PACKS` for the world generation and large packs, and `OWNER_MODS` for the server mod directory, or select a setup with `--case`.

For a full-pack startup audit, use the release JAR's `overclocked-groups.json` as the inventory. Compare startup status against every enabled group's raw fingerprints and mixin targets. In an isolated copy of the pack, resolve targets without initializing them after server bootstrap and check the applied mixins, treating optional or wrong-side classes separately. For runtime guards, preflight those that only inspect bytecode; exercise the remainder with a small three-dimension generation and reload. Compare `/chunkgen status` before and after, and move any newly discovered safe guard into startup preflight. Don't eagerly initialize all target classes in normal startup.

For a pack comparison run `tools/check.py --ordered --density --lux --pack-dir "$PACKS/worldgen/mods" --heap 6144 --out OUTPUT` with and without `--baseline`. Compare `features.tsv`, `checksums.tsv`, `complete.tsv` and `density.bin` under `world-1`. A separate `--draws` run records feature random bits in the first chunk. The trace changes the random source method, so the carver shortcut switches off for that run.
