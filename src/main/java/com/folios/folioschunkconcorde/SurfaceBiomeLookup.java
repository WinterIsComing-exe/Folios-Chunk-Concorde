package com.folios.folioschunkconcorde;

import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;

/**
 * Biome lookups for one chunk's surface pass.
 *
 * <p>Surface rules ask for a biome at almost every block, and each time the world region looks up which chunk that is.
 * Only the chunk and its eight neighbours can be asked for, and their biomes are already final at this step, so each
 * of the nine is looked up once. One instance serves one chunk on one thread.
 */
public final class SurfaceBiomeLookup implements BiomeManager.NoiseBiomeSource {
    private final WorldGenRegion region;
    private final int minX;
    private final int minZ;
    private final ChunkAccess[] chunks = new ChunkAccess[9];

    public SurfaceBiomeLookup(WorldGenRegion region, ChunkPos center) {
        this.region = region;
        this.minX = center.x - 1;
        this.minZ = center.z - 1;
    }

    @Override
    public Holder<Biome> getNoiseBiome(int quartX, int quartY, int quartZ) {
        int chunkX = QuartPos.toSection(quartX);
        int chunkZ = QuartPos.toSection(quartZ);
        int dx = chunkX - this.minX;
        int dz = chunkZ - this.minZ;
        if (dx >= 0 && dx < 3 && dz >= 0 && dz < 3) {
            ChunkAccess chunk = this.chunks[dz * 3 + dx];
            if (chunk == null) {
                chunk = this.region.getChunk(chunkX, chunkZ, ChunkStatus.BIOMES, false);
                this.chunks[dz * 3 + dx] = chunk;
            }
            if (chunk != null) return chunk.getNoiseBiome(quartX, quartY, quartZ);
        }
        return this.region.getNoiseBiome(quartX, quartY, quartZ);
    }
}
