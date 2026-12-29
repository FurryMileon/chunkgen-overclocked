# Chunkgen Overclocked

A Fabric add-on for C2ME that speeds up terrain generation, lighting and chunk saves. It works on the server. Players don't need to install it.

![Chunks per second](docs/speed.svg)

![Memory](docs/memory.svg)

## Install

Use Minecraft 26.4.1 and Java 25. Put the jar from [Releases](https://github.com/FurryMileon/chunkgen-overclocked/releases) and [C2ME .175](https://modrinth.com/mod/c2me-fabric/version/vzQuYLE3) in `mods/`. [ScalableLux .11](https://modrinth.com/mod/scalablelux/version/L9ECf5wf) is optional. Run `/chunkgen status` to see which optimizations are active.

## How it was measured

Ryzen 9 7950X3D, 32 threads, `-Xmx10G`, Minecraft 26.4.1, C2ME .175, ScalableLux .11. Every server first generated 25,000 chunks to warm up. The time includes the final save, and every chunk was checked on disk. Results vary by about 1%.

<details>
<summary>Numbers</summary>

| Speed | Stock | With this mod |
|---|---:|---:|
| Plain world | 1,412 | **7,626** |
| 54 world generation mods | 637 | **1,756** |
| 142 server mods | 893 | **1,802** |

| Memory, plain world | Stock | With this mod |
|---|---:|---:|
| Heap peak | 10.0 GiB | **4.5 GiB** |
| Process peak | 11.2 GiB | **6.0 GiB** |
| Garbage per chunk | 5,242 KiB | **868 KiB** |

Stock means C2ME and ScalableLux. The 142-mod and memory rows come from an earlier build.

</details>

<details>
<summary>Against GA2</summary>

GA2 has no 26.4.1 version, so the game versions differ. Same terrain mods: Terralith, Biomes O' Plenty, Nullscape. No GPU.

| | Chunks per second |
|---|---:|
| GA2 2.1.1.281 on 26.1.2 | 1,723 |
| This mod on 26.4.1 | **2,070** |
| This mod with ScalableLux | **2,127** |

</details>

## More

[Tested mods and how to build](docs/compatibility.md)

Licence: [LGPL-3.0-only](LICENSE). See [NOTICE](NOTICE) for the C2ME, FlowSched, ScalableLux and native code credits.
