package dev.ryanland.dfoptimizer;

import java.util.HashMap;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.status.ChunkStatus;

/**
 * Finds the plot bounds without CodeClient, for plots where you don't have dev: from the codespace strip.
 *
 * Measured in play mode (Basic, Large and Massive plots, compared against CodeClient): the
 * codespace lies directly west of the plot and has a glass column every 3 blocks (one glass block
 * per code layer); the easternmost one is at origin - 2. The strip runs in z from origin to
 * origin + size, so its length is the plot size + 1 (51/101/301). Mega: the codespace is 300 wide,
 * so the pattern continues much further west.
 *
 * An empty codespace has no glass, but every codespace has a stone U on its floor (see detectU),
 * so that is tried first.
 *
 * Searches loaded chunks westwards, including from the east side of the player's codespace in dev.
 */
final class PlotDetect {
	record Bounds(int x, int z, String size, String source) {}

	record Result(int lastGlassX, int stripMinZ, int stripMaxZ, boolean minComplete, boolean maxComplete,
			int columnsWest, boolean columnsComplete) {
		boolean zComplete() {
			return minComplete && maxComplete;
		}

		int originX() {
			return lastGlassX + 2;
		}

		/** North edge found: use it; otherwise the south edge minus the codespace length (Mega: 300, not 1000). */
		int originZ() {
			String size = size();
			return minComplete || size == null ? stripMinZ : stripMaxZ - PlotFilter.SIZES.get(size).codeLength();
		}

		int stripLength() {
			return stripMaxZ - stripMinZ + 1;
		}

		/** null when not certain (strip edge not loaded, or not a standard length). */
		String size() {
			if (!minComplete && !maxComplete) return null;
			if (columnsWest > 12) return "MEGA";
			if (zComplete()) {
				String size = PlotFilter.sizeFromWidth(stripLength() - 1);
				if ("BASIC".equals(size) || "LARGE".equals(size)) return size;
				return columnsComplete && "MASSIVE".equals(size) ? size : null;
			}
			// One end not loaded (distant chunks), but the strip is already longer than Large and the
			// pattern is 20 wide (not Mega): then it is Massive (seen without Sodium).
			if (columnsComplete && stripLength() > 101 + 3) return "MASSIVE";
			return null;
		}
	}

	private static final int GLASS_PER_COLUMN = 1, PERIOD = 3, COLUMNS = 6, MAX_SEARCH = 1100;
	/** Height of the codespace floor (measured: 49); a little margin in case a node differs. */
	private static final int FLOOR_MIN_Y = 45, FLOOR_MAX_Y = 53;
	/**
	 * Start with quick retries while chunks arrive, then retry every 2 s. After MAX_TRIES, retry once the player has moved
	 * 32 blocks: on a Mega plot the server only loads ~8 chunks around you, so the codespace only
	 * comes into view when you walk towards the west side (spawn can be 1000 blocks away).
	 */
	private static final int MAX_TRIES = 30, MOVE = 32;

	private static Object session;
	private static Level level;
	private static Bounds result;
	private static int wait, tries, lastX, lastZ;

	private PlotDetect() {}

	static void reset() {
		session = null;
		level = null;
		result = null;
	}

	/** Restarts per visit or mode; searches loaded chunks until it has matching bounds. */
	static Bounds current(Minecraft mc, String mode, Object session) {
		if (session != PlotDetect.session || mc.level != level) {
			PlotDetect.session = session;
			level = mc.level;
			result = null;
			tries = 0;
			wait = 10;
		}
		if (result != null || mc.level == null || mc.player == null) return result;
		if (--wait > 0) return null;
		wait = tries < 3 ? 10 : 40;
		int px = mc.player.getBlockX(), pz = mc.player.getBlockZ();
		if (tries >= MAX_TRIES && Math.abs(px - lastX) < MOVE && Math.abs(pz - lastZ) < MOVE) return null;
		lastX = px;
		lastZ = pz;
		tries++;
		int startX = "Dev".equals(mode) ? loadedEast(mc.level, px, pz) : px;
		Result r = detect(mc.level, startX, pz);
		// Only lock it in once it is certain: without Sodium distant chunks load more slowly, and a
		// strip with one end not loaded yet gives no size.
		PlotFilter.View bounds = r == null ? null : PlotFilter.viewFor(mode, r.originX(), r.originZ(), r.size());
		if (bounds != null && bounds.containsBlock(px, pz)) {
			result = new Bounds(r.originX(), r.originZ(), r.size(), "codespace");
			DFOptimizerClient.LOG.info("Plot detection (player {},{}): origin {},{}, {} (strip z {}..{}, length {}, {} glass columns, attempt {})",
					px, pz, r.originX(), r.originZ(), r.size(), r.stripMinZ(), r.stripMaxZ(), r.stripLength(), r.columnsWest(), tries);
		} else if (!"Dev".equals(mode)) {
			result = FloatingPlotDetect.detect(mc.level, px, pz);
		}
		if (result == null && tries == MAX_TRIES) {
			DFOptimizerClient.LOG.info("Plot detection: after {} attempts no matching codespace near {},{}{}", tries, px, pz,
					r == null ? "" : String.format(" (candidate strip z %d..%d)", r.stripMinZ(), r.stripMaxZ()));
		}
		return result;
	}

	private static int loadedEast(Level level, int x, int z) {
		int limit = x + PlotFilter.SIZES.get("MEGA").codeWidth();
		while (x < limit && loaded(level, x + 1, z)) x++;
		return x;
	}

	/** The stone U first (also there in an empty codespace), then the glass layers (underground code). */
	static Result detect(Level level, int px, int pz) {
		Result u = detectU(level, px, pz);
		return u != null ? u : detectGlass(level, px, pz);
	}

	/**
	 * Every codespace has a stone outline on the floor, open towards the plot (measured on an empty
	 * Basic plot against CodeClient): a west leg at origin - width running z origin..origin + length,
	 * and a north and south leg from there to origin - 1. Code sits on top of it, so the floor
	 * layer itself stays stone. Underground code can replace it; then the glass search takes over.
	 */
	static Result detectU(Level level, int px, int pz) {
		for (int x = px; x >= px - MAX_SEARCH; x--) {
			if (!loaded(level, x, pz)) return null;
			for (int y = FLOOR_MIN_Y; y <= FLOOR_MAX_Y; y++) {
				if (!isStone(level, x, y, pz)) continue;
				Result r = uAt(level, x, y, pz);
				if (r != null) return r;
			}
		}
		return null;
	}

	/** (x, z) is on the west leg of a U at height y: returns the plot it belongs to, or null. */
	private static Result uAt(Level level, int x, int y, int z) {
		int minZ = z, maxZ = z;
		while (true) {
			if (!loaded(level, x, minZ - 1)) return null;
			if (!isStone(level, x, y, minZ - 1)) break;
			if (--minZ < z - 310) return null;
		}
		while (true) {
			if (!loaded(level, x, maxZ + 1)) return null;
			if (!isStone(level, x, y, maxZ + 1)) break;
			if (++maxZ > z + 310) return null;
		}
		// length 50/100/300 (Mega: also 300, but 300 wide)
		String size = PlotFilter.sizeFromWidth(maxZ - minZ);
		if (size == null || size.equals("MEGA")) return null;
		int width = legWidth(level, x, y, minZ);
		if (width < 0 || width != legWidth(level, x, y, maxZ)) return null;
		boolean mega = width == 300;
		if (!mega && width != 20) return null;
		if (mega && !size.equals("MASSIVE")) return null;
		int originX = x + width;
		return new Result(originX - 2, minZ, maxZ, true, true, mega ? 100 : COLUMNS, true);
	}

	/** Length of the stone leg eastwards from (x, z), or -1 when its end is not loaded. */
	private static int legWidth(Level level, int x, int y, int z) {
		int w = 0;
		while (w <= 310) {
			if (!loaded(level, x + w, z)) return -1;
			if (!isStone(level, x + w, y, z)) return w;
			w++;
		}
		return -1;
	}

	private static boolean isStone(Level level, int x, int y, int z) {
		return level.getBlockState(new BlockPos(x, y, z)).is(net.minecraft.world.level.block.Blocks.STONE);
	}

	static Result detectGlass(Level level, int px, int pz) {
		Map<Long, Integer> cache = new HashMap<>();
		Integer last = null;
		for (int x = px; x >= px - MAX_SEARCH; x--) {
			if (!loaded(level, x, pz)) return null;
			if (isStripEnd(level, cache, x, pz)) {
				last = x;
				break;
			}
		}
		if (last == null) return null;

		// how far the glass pattern continues to the west (20 wide: 6 columns, Mega: ~100)
		int columns = 0;
		while (columns < 120 && loaded(level, last - columns * PERIOD, pz)
				&& glass(level, cache, last - columns * PERIOD, pz) >= GLASS_PER_COLUMN) columns++;
		boolean columnsComplete = columns < 120 && loaded(level, last - columns * PERIOD, pz);

		// z ends of the strip along the easternmost glass column
		int minZ = pz, maxZ = pz;
		boolean minComplete = true, maxComplete = true;
		while (true) {
			if (!loaded(level, last, minZ - 1)) { minComplete = false; break; }
			if (glass(level, cache, last, minZ - 1) < GLASS_PER_COLUMN) break;
			minZ--;
		}
		while (true) {
			if (!loaded(level, last, maxZ + 1)) { maxComplete = false; break; }
			if (glass(level, cache, last, maxZ + 1) < GLASS_PER_COLUMN) break;
			maxZ++;
		}
		return new Result(last, minZ, maxZ, minComplete, maxComplete, columns, columnsComplete);
	}

	/**
	 * x is the easternmost glass column of a strip: six glass columns at x, x-3, ..., x-15, with
	 * columns holding less glass in between. One glass layer is enough (a codespace with a single
	 * layer has one); the in-between columns keep a glass floor in a build from matching.
	 */
	private static boolean isStripEnd(Level level, Map<Long, Integer> cache, int x, int z) {
		// The first loaded strip column is not necessarily its east edge (especially on Mega).
		if (!loaded(level, x + PERIOD, z) || glass(level, cache, x + PERIOD, z) >= GLASS_PER_COLUMN) return false;
		for (int i = 0; i < COLUMNS; i++) {
			int gx = x - i * PERIOD;
			if (!loaded(level, gx - 2, z) || !loaded(level, gx, z)) return false;
			int g = glass(level, cache, gx, z);
			if (g < GLASS_PER_COLUMN) return false;
			if (glass(level, cache, gx - 1, z) >= g || glass(level, cache, gx - 2, z) >= g) return false;
		}
		return true;
	}

	static boolean loaded(Level level, int x, int z) {
		return level.getChunkSource().getChunk(x >> 4, z >> 4, ChunkStatus.FULL, false) != null;
	}

	/** Number of glass blocks (not panes) in the column. */
	private static int glass(Level level, Map<Long, Integer> cache, int x, int z) {
		return cache.computeIfAbsent(BlockPos.asLong(x, 0, z), k -> {
			int n = 0;
			BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
			for (int y = level.getMinY(); y < level.getMaxY(); y++) {
				BlockState st = level.getBlockState(p.set(x, y, z));
				if (st.isAir()) continue;
				String id = BuiltInRegistries.BLOCK.getKey(st.getBlock()).getPath();
				if (id.endsWith("glass") && !id.contains("pane")) n++;
			}
			return n;
		});
	}
}
