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
 * <p>Surface rules ask for a biome at almost every block, and each time the world region finds the chunk, then the
 * section, then reads the section's packed biome storage. The answers come from a few thousand 4x4x4 cells that are
 * already final at this step, so each cell is read once and remembered. One instance serves one chunk on one thread.
 */
public final class SurfaceBiomeLookup implements BiomeManager.NoiseBiomeSource {
    /** The chunk's own four cells plus one on each side, which is as far as the biome zoom reaches. */
    private static final int WIDTH = 6;

    private final WorldGenRegion region;
    private final int minChunkX;
    private final int minChunkZ;
    private final ChunkAccess[] chunks = new ChunkAccess[9];
    private final int minX;
    private final int minY;
    private final int minZ;
    private final int height;
    private final Holder<Biome>[] cells;

    @SuppressWarnings("unchecked")
    public SurfaceBiomeLookup(WorldGenRegion region, ChunkPos center) {
        this.region = region;
        this.minChunkX = center.x - 1;
        this.minChunkZ = center.z - 1;
        this.minX = QuartPos.fromSection(center.x) - 1;
        this.minZ = QuartPos.fromSection(center.z) - 1;
        this.minY = QuartPos.fromBlock(region.getMinBuildHeight()) - 1;
        this.height = QuartPos.fromBlock(region.getHeight()) + 2;
        this.cells = (Holder<Biome>[]) new Holder<?>[WIDTH * WIDTH * this.height];
    }

    @Override
    public Holder<Biome> getNoiseBiome(int quartX, int quartY, int quartZ) {
        int x = quartX - this.minX;
        int y = quartY - this.minY;
        int z = quartZ - this.minZ;
        if (x < 0 || x >= WIDTH || z < 0 || z >= WIDTH || y < 0 || y >= this.height) {
            return this.read(quartX, quartY, quartZ);
        }
        int index = (y * WIDTH + z) * WIDTH + x;
        Holder<Biome> biome = this.cells[index];
        if (biome == null) {
            biome = this.read(quartX, quartY, quartZ);
            this.cells[index] = biome;
        }
        return biome;
    }

    private Holder<Biome> read(int quartX, int quartY, int quartZ) {
        int chunkX = QuartPos.toSection(quartX);
        int chunkZ = QuartPos.toSection(quartZ);
        int dx = chunkX - this.minChunkX;
        int dz = chunkZ - this.minChunkZ;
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
