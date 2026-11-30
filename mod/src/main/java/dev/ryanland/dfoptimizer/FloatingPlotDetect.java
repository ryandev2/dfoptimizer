package dev.ryanland.dfoptimizer;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;

/** Detects the edge of a floating plot whose codespace is outside the loaded chunks. */
final class FloatingPlotDetect {
	// DiamondFire 9.0 floating test plots use a 2048-block grid
	// in the positive allocation area. The grid only supplies candidates; check the loaded edge below.
	private static final int AREA_START = 5_242_880;
	private static final int SLOT_SPACING = 2048, X_OFFSET = 816, Z_OFFSET = 512;
	private static final int SAMPLE_SPACING = 8;

	private FloatingPlotDetect() {}

	static PlotDetect.Bounds detect(Level level, int px, int pz) {
		if (!Level.OVERWORLD.equals(level.dimension()) || px < AREA_START || pz < AREA_START || level.getMinY() > 0) return null;
		int x = slotOrigin(px, X_OFFSET), z = slotOrigin(pz, Z_OFFSET);
		for (var entry : PlotFilter.SIZES.entrySet()) {
			int width = entry.getValue().size();
			int east = x + width, south = z + width;
			if (px > east || pz > south) continue;

			// Check three rows along the transition to DiamondFire's generated ground.
			// The plot-side blocks can be air or part of the build.
			int sampleZ = Math.clamp(pz, z + SAMPLE_SPACING, south - SAMPLE_SPACING);
			if (!hasTerrainEdge(level, east, sampleZ - SAMPLE_SPACING)
					|| !hasTerrainEdge(level, east, sampleZ)
					|| !hasTerrainEdge(level, east, sampleZ + SAMPLE_SPACING)) continue;

			// Reject an east edge that demonstrably continues past either predicted Z boundary.
			if (hasTerrainEdge(level, east, z - 1) || hasTerrainEdge(level, east, south + 1)) continue;
			return new PlotDetect.Bounds(x, z, entry.getKey(), "floating terrain");
		}
		return null;
	}

	private static int slotOrigin(int coordinate, int offset) {
		return Math.floorDiv(coordinate - offset, SLOT_SPACING) * SLOT_SPACING + offset;
	}

	private static boolean hasTerrainEdge(Level level, int east, int z) {
		return PlotDetect.loaded(level, east, z)
				&& PlotDetect.loaded(level, east + 1, z)
				&& PlotDetect.loaded(level, east + 2, z)
				&& !isGeneratedGround(level, east, z)
				&& isGeneratedGround(level, east + 1, z)
				&& isGeneratedGround(level, east + 2, z);
	}

	private static boolean isGeneratedGround(Level level, int x, int z) {
		return level.getBlockState(new BlockPos(x, 0, z)).is(Blocks.BEDROCK)
				&& level.getBlockState(new BlockPos(x, 4, z)).is(Blocks.STONE)
				&& level.getBlockState(new BlockPos(x, 49, z)).is(Blocks.GRASS_BLOCK);
	}
}
