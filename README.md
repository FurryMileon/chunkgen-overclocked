# Chunkgen Overclocked

A Fabric add-on for C2ME that speeds up terrain generation, lighting and chunk saves. It works on the server. Players don't need to install it.

> If something here is useful for your project, take it, the code or just the idea. The code is [LGPL-3.0-only](LICENSE), so what you take stays open and keeps its credits. ishland and zenXArch are free to use the parts I wrote in any way and under any licence, no credit needed. The author of GeneratorAccelerator2 can do the same on one condition: no claims against any other project for using this code or these optimizations.

![Saved chunks per second](docs/speed.svg)

![Peak server process memory](docs/memory.svg)

## Install

Use Minecraft 26.4.1 and Java 25. Put the jar from [Releases](https://github.com/FurryMileon/chunkgen-overclocked/releases) and [C2ME .175](https://modrinth.com/mod/c2me-fabric/version/vzQuYLE3) in `mods/`. [ScalableLux .11](https://modrinth.com/mod/scalablelux/version/L9ECf5wf) is optional. Run `/chunkgen status` to see which optimizations are on.

On newer C2ME builds, the storage and scheduler shortcuts, worker override, Chunky integration and Vulkan stay off. Other C2ME optimizations still need matching bytecode.

## Experimental Vulkan terrain

Vulkan speeds up pregeneration with Chunky, most of all with world generation mods. It did not make chunks load faster for players, neither for one player on 8 CPU threads nor for 50 bots on 32, so those chunks stay on the CPU. It has only been tested on an RTX 5080. It needs extra RAM and video memory, and the first run with many mods can spend a minute or two compiling shaders.

Set `gpu.terrain` in `config/chunkgen_overclocked.properties` and restart:

- `1`: CPU only.
- `2`: use Vulkan for Chunky while nobody is online.
- `3` (default): also use Vulkan with players online and in singleplayer. Chunks around players stay on the CPU.

While a game uses the same card, Chunky sends it smaller batches. If Overclocked cannot read the load of the card, it does the same whenever someone is online.

Overclocked checks the first GPU batches against the CPU for each device, driver, mod version and shader set, and remembers whether to use Vulkan.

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
| Plain | Chunky | 1,603 | 5,105 | 5,479 | 2,824 | 3,588 |
| Plain | Square harness | — | 5,118 | 5,957 | 2,794 | 3,937 |
| Worldgen pack | Chunky | — | 2,438 | 3,416 | 1,560 | 2,663 |
| Worldgen pack | Square harness | — | 2,480 | 3,691 | 1,535 | 2,737 |

</details>

## Known issues

- With Distant Horizons 3.5.0 and at least one player online, singleplayer included, Chunky runs at the speed Distant Horizons builds LODs, roughly 800 to 900 chunks per second on the machine above. Going faster would leave holes in the LODs. On an empty server Chunky runs at full speed and the LODs are built afterwards.

### Mods that switch some optimizations off

Some mods change the same generation code. Overclocked then leaves the parts they touch to the original code and prints a frame titled "optimizations suspended" at startup. You don't have to remove anything: the world generates as it should, only slower. The last column is a rough estimate from earlier measurements of each part, not a benchmark with these mods.

| Mod | What is switched off | Generation slower by about |
|---|---|---:|
| Tectonic | aquifers, because it moves the lava level | up to 2.5% |
| Flowing Fluids | part of feature placement, sculk, snow | 2 to 3%, up to 9% in biomes with sculk |
| Lomka | most of the surface, region, ore and sculk work | a third |
| Chunksmith, Forge Ender Tech | the autosave shortcut | close to nothing |
| Structure Layout Optimizer | the jigsaw shortcut | close to nothing |

If you see the frame with another mod, please [open an issue](https://github.com/FurryMileon/chunkgen-overclocked/issues) and paste it.

## More

[Tested mods and how to build](docs/compatibility.md)

## Licence

| Where | From | Licence |
|---|---|---|
| `src/patch/java/com/ishland/c2me/`, native noise code in `src/patch/c/` | [C2ME](https://github.com/RelativityMC/C2ME-fabric) | LGPL-3.0-only |
| `src/patch/java/com/ishland/flowsched/` | [FlowSched](https://github.com/FurryMileon/FlowSched/tree/4a9c87e) | MIT |
| `src/main/java/io/github/furrymileon/overclocked/{lux,mixin/lux}/`, `src/patch/java/com/ishland/c2me/rewrites/chunksystem/mixin/scalablelux/` | [ScalableLux](https://github.com/RelativityMC/ScalableLux) | LGPL-3.0-only |
| `src/patch/c/vendor/libdeflate/`, `src/patch/c/region_zlib.c` | [libdeflate](https://github.com/ebiggers/libdeflate) | MIT |
| `src/main/java/io/github/furrymileon/overclocked/gpu/DensityBackend.java`, `tools/terrain-prototype/` | [minecraft-terrain-cuda](https://github.com/bonquifo/minecraft-terrain-cuda) | MIT |
| `src/patch/c/includes/FastNoiseLite.h` | [FastNoiseLite](https://github.com/Auburn/FastNoiseLite) | MIT |

[LICENSE](LICENSE) · [NOTICE](NOTICE)
