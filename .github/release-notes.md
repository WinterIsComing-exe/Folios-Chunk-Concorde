Release for Minecraft 1.21.1, NeoForge 21.1.268, Java 21.

Replaces the 1.1 jar published on 2026-12-31. Changes since that file:

- Much faster in modded End worlds: 2.9x unmodded in CI, up from 1.25x.
- Faster surface painting in the Nether, fewer pauses in decoration.
- Much faster beside Streams Reflowing. The 1.1 jar published on 2026-12-31 made it switch off its own shortcut for planning streams.
- Other mods get vanilla's noise router again; world generation still uses the compiled one.
- The base height cache was removed; it saved almost nothing.
- Overworld speed on Terralith + Tectonic is about 2x to 2.3x unmodded (4 vCPU CI runner).

Figures, limits and compatibility are in the README. Try it on a copy of your world first.
