Fix release for Minecraft 1.21.1, NeoForge 21.1.268, Java 21.

- Much faster beside Streams Reflowing. 1.1 made it switch off its own shortcut for planning streams. On a 78-mod server list this release measured 25.5 chunks/s, against 17.6 for 1.1 and 16.6 unmodded (4 vCPU CI runner).
- Other mods get vanilla's noise router again; world generation still uses the compiled one.
- The base height cache was removed; it saved almost nothing.
- Speed on Terralith + Tectonic is unchanged (about 2x unmodded).

Figures, limits and compatibility are in the README. Try it on a copy of your world first.
