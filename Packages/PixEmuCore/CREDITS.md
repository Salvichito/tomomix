# Tamagotchi Pix

The ARM interpreter and Sonix SNC7320 board, graphics, audio, camera and snapshot
code come from [maragotchi/tamacube](https://github.com/maragotchi/tamacube/tree/2dca16f022318be0e059b04836bfd6ee5e9f7d5c/tools/pix/pc_core)
under GPLv3. See the upstream [credits](https://github.com/maragotchi/tamacube/blob/2dca16f022318be0e059b04836bfd6ee5e9f7d5c/NOTICE.md).
The interpreter is included as arm_core.inc by pix_cpu.c. The snapshot writer
clears host pointers and the renderer has a Pix-specific symbol to avoid a name collision. Tomomix supplies its own mobile host, audio, input,
import and persistence bridges. No firmware or download catalogue is bundled.
