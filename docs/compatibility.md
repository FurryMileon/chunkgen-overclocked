# Compatibility

Use Fabric for Minecraft 26.4.1 with Java 25 and C2ME .175. ScalableLux .11 is optional. The native helpers build for x86-64 Linux and Windows. Other platforms can run the Java code.

`/chunkgen status` lists active, disabled and suspended groups. A changed method disables the shortcuts that rely on it. You can also set a group to `false` in `config/chunkgen_overclocked.properties` and restart.

## World generation

- C2ME's `useDensityFunctionCompiler` setting controls generated density loops. `default` leaves small graphs alone, `true` requests compilation in every dimension and `false` turns it off.
- TerraBlender uses separate region caches for each worker. Lithostitched can reuse a sampled density volume within one chunk. Repurposed Structures gets a separate processor list for each template placement.
- Lithium keeps its block counts and random-tick index. ScalableLux inherits sky light across omitted air sections on reload.
- WorldWeaver 26.401.4 keeps its structure shaping and surface rules with the terrain optimizations enabled. BetterEnd 26.401.4 saves pillar heights one write at a time when `betterend.world-state` is enabled.

## Known problems

The 142-jar test pack started and saved, but Fabrolia logged that FastUtil's `Object2LongOpenHashMap` had already loaded. This also happened without Chunkgen Overclocked. Longer runs logged out-of-range reads near a Terralith village on both builds. One run reported a closed Distant Horizons database during shutdown.

## Building and checking

Run `./gradlew build` with Java 25, CMake, Clang, LLVM and lld. The server comparisons in `tools/` need the separate C2ME test rig and an accepted Minecraft EULA. Set `C2ME_RIG`, `PACKS` and `LANE` to your local paths. `tools/parity.sh OUTPUT` compares terrain, features, lighting and reloads. Give each run a new output directory.

Before releasing, run `tools/first-start.py OUTPUT --server FABRIC_SERVER --jar RELEASE_JAR`. This starts each of the five setups with no config directory, generates and saves 289 chunks, then checks them again after restart. Keep server mods' optional service ports free while the matrix runs.

For a pack comparison run `tools/check.py --ordered --density --lux --pack-dir "$PACKS/worldgen/mods" --heap 6144 --out OUTPUT` with and without `--baseline`. Compare `features.tsv`, `checksums.tsv`, `complete.tsv` and `density.bin` under `world-1`. A separate `--draws` run records feature random bits in the first chunk. The trace changes the random source method, so the carver shortcut switches off for that run.
