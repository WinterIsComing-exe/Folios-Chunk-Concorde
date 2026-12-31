Worldgen and pregeneration accelerator for Minecraft 1.21.1, NeoForge 21.1.268, Java 21. First release.

- About 2x unmodded pregen speed on 4 vCPU CI runners (2.01x to 2.38x, depending on CPU and run length).
- Exact cell skipping: nothing about the terrain is guessed.
- The server thread no longer spins on chunk unloads, and stopping in the middle of a pregen no longer hangs.
- Terrain is compared with unmodded in CI, Overworld only. Decoration features are not reproduced position for position.
- C2ME and Moonrise: Concorde stands down and you get their speed.

Figures, limits and compatibility are in the README. Try it on a copy of your world first.
