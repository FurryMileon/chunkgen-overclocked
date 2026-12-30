# Chunkgen Overclocked

A Fabric add-on for C2ME that speeds up terrain generation, lighting and chunk saves. It works on the server. Players don't need to install it.

![Chunks per second](docs/speed.svg)

![Memory](docs/memory.svg)

## Install

Use Minecraft 26.4.1 and Java 25. Put the jar from [Releases](https://github.com/FurryMileon/chunkgen-overclocked/releases) and [C2ME .175](https://modrinth.com/mod/c2me-fabric/version/vzQuYLE3) in `mods/`. [ScalableLux .11](https://modrinth.com/mod/scalablelux/version/L9ECf5wf) is optional. Run `/chunkgen status` to see which optimizations are active.

## How it was measured

Ryzen 9 7950X3D, 32 threads, `-Xmx10G`, Minecraft 26.4.1, C2ME .175 and ScalableLux .11. Each server warmed up on 25,000 chunks, then saved 100,000 in the plain world or 50,000 with a mod pack. The averages include the final save and filesystem sync, and every chunk was checked on disk.

The 1.1 figures were measured with the 1.1.0 build; 1.1.1 changes compatibility only.

<details>
<summary>Numbers</summary>

| Chunks saved per second | Stock | 1.1 |
|---|---:|---:|
| Plain world | 1,412 | **7,318** |
| 54 world generation mods | 637 | **2,084** |
| 142 server mods | 893 | **2,293** |

| Memory, plain world | Stock | 1.1 |
|---|---:|---:|
| Mean peak heap | 10.0 GiB | **4.50 GiB** |
| Mean peak process memory | 11.2 GiB | **6.22 GiB** |
| Allocated per chunk | 5,242 KiB | **834 KiB** |

Stock is C2ME with ScalableLux, measured separately. The stock 142-mod pack used a different Fabrolia build.

</details>

<details>
<summary>Against GA2</summary>

Earlier CPU-only comparison on the same route with Terralith, Biomes O' Plenty and Nullscape. After a 25,000-chunk warm-up, each run saved and verified 18,750 chunks. GA2 has no 26.4.1 version, so the game and mod versions differ.

| | Chunks saved per second |
|---|---:|
| GA2 2.1.1.281 on 26.1.2 | 1,723 |
| This mod on 26.4.1 | **2,070** |
| This mod with ScalableLux | **2,127** |

</details>

## More

[Tested mods and how to build](docs/compatibility.md)

Licence: [LGPL-3.0-only](LICENSE). See [NOTICE](NOTICE) for the C2ME, FlowSched, ScalableLux and native code credits.
