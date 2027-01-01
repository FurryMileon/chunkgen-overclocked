# Compatibility

Use Fabric for Minecraft 26.4.1 with Java 25 and C2ME .175. ScalableLux .11 is optional. The native helpers build for x86-64 Linux and Windows. Other platforms can run the Java code.

With newer C2ME builds, the storage and scheduler shortcuts, worker override, Chunky integration and Vulkan stay off. Other C2ME groups still need matching bytecode. The server logs how many optimizations are on; `/chunkgen status` lists them.

`/chunkgen status` lists active, disabled and suspended groups. Placement and climate stay active with foreign hooks whose original order, arguments and return handling can be preserved; the command names those mods. Unproven changes still disable the affected shortcuts. You can also set a group to `false` in `config/chunkgen_overclocked.properties` and restart.

## World generation

- C2ME's `useDensityFunctionCompiler` setting controls generated density loops. `default` leaves small graphs alone, `true` requests compilation in every dimension and `false` turns it off.
- TerraBlender uses separate region caches for each worker. Lithostitched can reuse a sampled density volume within one chunk. Repurposed Structures gets a separate processor list for each template placement.
- Lithium keeps its block counts and random-tick index. ScalableLux inherits sky light across omitted air sections on reload.
- `gpu.terrain=3` (default) uses Vulkan during eligible pregeneration, also with players online and in singleplayer. Chunks within 32 chunks of a player's view stay on the CPU. `2` uses Vulkan only on empty dedicated servers and `1` never does. Old settings still work. `/chunkgen status` shows the selected adapter, self-check, GPU work and CPU fallback. A game on the same card reduces batch size and concurrent work. When the load is unknown, as on AMD and Intel cards, someone being online counts as a game.
- Chunky 1.5.123 can use faster pregeneration, and it yields while a player loads their spawn. With players online it keeps at most about 0.4 seconds of work queued, up to 1,024 chunks, and backs off when ticks take 40 ms or longer. Unsupported versions use Chunky's regular generation.
- With Distant Horizons 3.5.0 and Chunky 1.5.123, `dh.backlog` records new Chunky tickets in the dimension's `data/chunkgen-dh.wal` before loading them. Chunky can finish while LODs are pending. Leave the server running without players to finish them, since with players online DH builds LODs for new chunks itself and Chunky slows down to the speed of DH; `/chunkgen status` shows progress. The backlog survives a restart and picks up the latest saved blocks, including edits made after a pause or cancel. Keep the journal with its world until it disappears. An unsupported DH version leaves it untouched.
- Other ways of generating chunks can still overload DH's queue. If DH reports dropped updates, slow down the producer. For distant generation that saves Minecraft chunks, use DH's `INTERNAL_SERVER` mode. `FEATURES` does not save them.
- WorldWeaver 26.401.4 keeps its structure shaping and surface rules with the terrain optimizations enabled. Its jigsaw hooks receive real shape objects for the two shape operations they inspect; other structure shortcuts stay enabled. Wrappers that forward the same arguments without needing those objects can wrap the shortcut directly. BetterEnd 26.401.4 saves pillar heights one write at a time when `betterend.world-state` is enabled.
- A foreign precipitation rule still runs at each position in the snow-and-freeze feature. The snow scan stays enabled; the whole-chunk skip only applies to unmodified precipitation.
- Region reads and biome palettes use holder identity, so changes to a holder's `equals` or `hashCode` alone do not disable those shortcuts. Checks still reject changes to the holder methods the shortcuts rely on.
- A validator in the palette packet writer can still throw on an invalid ID without disabling disk palette packing or world generation shortcuts. Redirects that change the ID or its inputs still suspend the affected shortcuts.
- With a foreign holder lookup, the scheduler reuses a neighborhood only when both generation stages have all of its holders pinned. Map lookups that are needed still take the original path.
- A hook that waits for a condition of its own, such as ViaFabricPlus changing sine and cosine only on old servers, does not suspend anything while the condition is false. Overclocked asks the same condition before it uses the cave and snow shortcuts, and runs the original code while it holds.
- These client mods run without suspending a generation group: AsyncParticles, Axiom, Carpet Org Addition, CombatEdit, CreativeCore, Entity Culling, FancyMenu, Freecam, Lychee, Polymer, Sodium and ViaFabricPlus.
- When a mod changes a terrain height or base-column query, `c2me.mod-calls` calls the original method every time rather than caching its result. The status lists the mod. Block, biome and shape shortcuts stay available.

## Known problems

The 142-jar test pack started and saved, but Fabrolia logged that FastUtil's `Object2LongOpenHashMap` had already loaded. This also happened without Chunkgen Overclocked. Longer runs logged out-of-range reads near a Terralith village on both builds. One run reported a closed Distant Horizons database during shutdown.

## Building and checking

Run `./gradlew build` with Java 25, CMake, Clang, LLVM and lld. The server comparisons in `tools/` need the separate C2ME test rig and an accepted Minecraft EULA. Set `C2ME_RIG` and `PACKS` for your setup. Set `LANE` if you use a command to allocate benchmark slots. `tools/parity.sh OUTPUT` compares terrain, features, lighting and reloads. Give each run a new output directory.

Before releasing, set `PACKS` and `OWNER_MODS`, then run `tools/first-start.py OUTPUT --server FABRIC_SERVER --jar RELEASE_JAR`. Each setup starts with no config directory, generates and saves 289 chunks, and verifies saved data and group status on restart. Pass `--existing-world WORLD` to start the owner case from a copy of that world. Keep server mods' optional service ports free while the matrix runs.

To run `tools/terrain-prototype/prepare.py`, set `MINECRAFT_SERVER_JAR` to the Minecraft 26.4.1 server jar.

After server bootstrap, the startup audit resolves every enabled group's mixin targets without initializing them, then initializes the guard owners listed in `overclocked-groups.json`. On the tested C2ME build, startup reports suspended groups together. Checks that need live world data can still update `/chunkgen status` and log a warning in play.

For a pack comparison run `tools/check.py --ordered --density --lux --pack-dir "$PACKS/worldgen/mods" --heap 6144 --out OUTPUT` with and without `--baseline`. Compare `features.tsv`, `checksums.tsv`, `complete.tsv` and `density.bin` under `world-1`. A separate `--draws` run records feature random bits in the first chunk. The trace changes the random source method, so the carver shortcut switches off for that run.
