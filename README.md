# Chunkgen Overclocked

A Fabric add-on for C2ME that speeds up terrain generation, lighting and chunk saves. It works on the server. Players don't need to install it.

![Saved chunks per second](docs/speed.svg)

![Peak server process memory](docs/memory.svg)

## Install

Use Minecraft 26.4.1 and Java 25. Put the jar from [Releases](https://github.com/FurryMileon/chunkgen-overclocked/releases) and [C2ME .175](https://modrinth.com/mod/c2me-fabric/version/vzQuYLE3) in `mods/`. [ScalableLux .11](https://modrinth.com/mod/scalablelux/version/L9ECf5wf) is optional. Run `/chunkgen status` to see which optimizations are on.

On newer C2ME builds, the storage and scheduler shortcuts, worker override, Chunky integration and Vulkan stay off. Other C2ME optimizations still need matching bytecode.

## Experimental Vulkan terrain

Vulkan speeds up pregeneration with Chunky, most of all with world generation mods. It did not make chunks load faster for players, neither for one player on 8 CPU threads nor for 50 bots on 32, so those chunks stay on the CPU. It has only been tested on an RTX 5080. It needs extra RAM and video memory, and the first run with many mods can spend a minute or two compiling shaders.

Set `gpu.terrain` in `config/chunkgen_overclocked.properties` and restart:

- `off` (default): use the CPU.
- `empty-server`: use Vulkan for eligible pregeneration while nobody is connected.
- `with-players`: also use Vulkan for distant Chunky work. Player-requested chunks stay on the CPU. If a player approaches the task area or server ticks run long, Chunky switches to the CPU.

On NVIDIA cards, Overclocked uses smaller batches when a recognized game is rendering on the same card. If those batches run late, it sends work back to the CPU. Use `gpu.terrain.check=true` on a disposable world to compare GPU results against the CPU.

On an empty server, Chunky gives the shaders time to compile before issuing generation tickets. Back-to-back tasks can reuse the warmed shaders. The driver cache is under `.cache/chunkgen-overclocked`.

Other pregenerators can call `Pregeneration.open(level, x, z, width, height)` on the server thread, use `apply(index)` for square-order tickets, and close the scope after their last ticket. Coordinates and dimensions are in chunks. These scopes use the GPU only on an empty server.

## Benchmarks

Ryzen 9 7950X3D, 32 threads, 10 GiB Java heap, RTX 5080. Overclocked ran with C2ME .175 and ScalableLux .11. Each long run warmed up on 25,000 chunks. The rates include the final save and filesystem sync. Every requested chunk was checked on disk.

| Saved chunks per second | Stock | Overclocked CPU | Overclocked RTX 5080 |
|---|---:|---:|---:|
| Plain world, 100,000 chunks | 1,412 | 7,318 | 9,042 |
| 142 server mods, 50,000 chunks | 893 | 2,329 | 3,731 |

Stock is C2ME with ScalableLux, measured separately.

<details>
<summary>Chunky and GeneratorAccelerator2</summary>

![Chunky GPU comparison](docs/chunky-gpu.svg)

These runs warmed up on 6,161 chunks and timed the next 24,947, including the final save and filesystem sync. The worldgen pack contains Terralith, Biomes O' Plenty and Nullscape with their required libraries. Overclocked ran once per cell on Minecraft 26.4.1. GA2 2.1.1.281 has no 26.4.1 build; its numbers are two-run means on Minecraft 26.1.2 with its own lighting. Both GPU columns use the RTX 5080.

| Saved chunks per second | Driver | Stock | Overclocked CPU | Overclocked GPU | GA2 CPU | GA2 GPU |
|---|---|---:|---:|---:|---:|---:|
| Plain | Chunky | 1,603 | 5,104.7 | 5,479.4 | 2,824 | 3,588 |
| Plain | Square harness | — | 5,117.5 | 5,956.6 | 2,794 | 3,937 |
| Worldgen pack | Chunky | — | 2,437.5 | 3,416.1 | 1,560 | 2,663 |
| Worldgen pack | Square harness | — | 2,480.4 | 3,690.6 | 1,535 | 2,737 |

</details>

## More

[Tested mods and how to build](docs/compatibility.md)

Licence: [LGPL-3.0-only](LICENSE). See [NOTICE](NOTICE) for the C2ME, FlowSched, ScalableLux and native code credits.

The Vulkan path adapts noise, biome and terrain code from [bonquifo's minecraft-terrain-cuda](https://github.com/bonquifo/minecraft-terrain-cuda) ([MIT](tools/terrain-prototype/LICENSE.bonquifo)).
