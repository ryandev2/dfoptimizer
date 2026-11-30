package dev.ryanland.dfoptimizer;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import java.io.Reader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Objects;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.level.block.entity.BlockEntity;

/**
 * On DiamondFire, only render your own plot: not other plots (or their codespaces), and your own
 * codespace only in dev mode.
 *
 * Why: an F3+L profile next to a codespace showed that the terrain itself costs almost nothing
 * (under 1%), but ~15,000 signs and chests do: drawing sign text, extracting render states and
 * client-side ticking together take well over half of the frame time. Most of them are on the
 * surrounding plots. Whatever falls outside the visible box:
 * - Sodium doesn't visit the section in its visibility search (OcclusionCullerMixin), so no
 *   terrain, no block entities and no rebuilds of that section;
 * - block entities get no renderer and don't tick client-side (block-precise, also in a section
 *   that is half in view).
 *
 * Plot bounds come from the current world and are reused across mode changes during the visit.
 * Floating plots may be loaded at different coordinates even on the same node.
 */
public final class PlotFilter {
	/**
	 * Margin around the plot. 0: the neighbouring plot's codespace (green glass) starts right next
	 * to the edge, and with a 2 block margin a strip of it was visible.
	 */
	static final int PAD = 0;

	/** Sizes as CodeClient knows them (Plot.Size): plot, codespace length (z), codespace width (-x). */
	record Dims(int size, int codeLength, int codeWidth) {}

	static final Map<String, Dims> SIZES = Map.of(
			"BASIC", new Dims(50, 50, 20),
			"LARGE", new Dims(100, 100, 20),
			"MASSIVE", new Dims(300, 300, 20),
			"MEGA", new Dims(1000, 300, 300));

	/** Visible area in world coordinates, x and z inclusive; y is ignored. */
	public record View(int minX, int maxX, int minZ, int maxZ) {
		public boolean containsBlock(int x, int z) {
			return x >= minX && x <= maxX && z >= minZ && z <= maxZ;
		}

		/** A section stays visible as soon as even one of its block columns is inside the box. */
		public boolean overlapsChunk(int chunkX, int chunkZ) {
			int x0 = chunkX << 4, z0 = chunkZ << 4;
			return x0 + 15 >= minX && x0 <= maxX && z0 + 15 >= minZ && z0 <= maxZ;
		}
	}

	private record Geometry(int x, int z, String size, String source) {
		View view(String mode) {
			return viewFor(mode, x, z, size);
		}
	}

	private static volatile View view;
	/** Set by OcclusionCullerMixin; this is how we notice a Sodium version where the hook no longer applies. */
	public static volatile boolean sodiumHookSeen;

	private static boolean enabled = true;
	/** Current DF node, from "Sending you to Node N" (each node has its own coordinates). */
	private static volatile String node = "?";
	private static final java.util.regex.Pattern NODE = java.util.regex.Pattern.compile("Sending you to (Private )?Node ([A-Za-z0-9_-]+)");
	private static String lastState = "";
	/** Short, user-facing version of the state for chat (the full state goes into the log). */
	private static volatile String summary = "";
	private static int ticksWithView;
	private static boolean warnedHook, warnedNoSodium;

	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

	/** Lazy: the offline checks call viewFor without a running Fabric Loader. */
	private static Path config() {
		return FabricLoader.getInstance().getConfigDir().resolve("dfoptimizer.json");
	}

	private PlotFilter() {}

	// ---- per frame / per block: just a volatile read and a few comparisons ----

	public static boolean hidesSection(int chunkX, int chunkZ) {
		View v = view;
		return v != null && !v.overlapsChunk(chunkX, chunkZ);
	}

	public static boolean hidesBlock(BlockPos pos) {
		return hidesBlock(pos.getX(), pos.getZ());
	}

	/** Also called from Sodium's mesh threads (LevelSliceMixin): just a volatile read. */
	public static boolean hidesBlock(int x, int z) {
		View v = view;
		return v != null && !v.containsBlock(x, z);
	}

	/** Entities on other plots; never yourself or what you are riding. */
	public static boolean hides(net.minecraft.world.entity.Entity e) {
		View v = view;
		if (v == null || v.containsBlock(e.getBlockX(), e.getBlockZ())) return false;
		Minecraft mc = Minecraft.getInstance();
		return e != mc.player && (mc.player == null || !e.hasIndirectPassenger(mc.player));
	}

	/** Only block entities in the client world; never a detached BE without a level (item rendering etc.). */
	public static boolean hides(BlockEntity be) {
		View v = view;
		if (v == null) return false;
		Level level = be.getLevel();
		return level != null && level.isClientSide() && !v.containsBlock(be.getBlockPos().getX(), be.getBlockPos().getZ());
	}

	// ---- geometry (pure, also used by the offline checks) ----

	/**
	 * Visible box for a mode, blocks inclusive. The plot is origin..origin + size (301 blocks for
	 * Massive; CodeClient Plot.isInArea), the codespace is origin - width..origin - 1 in x and
	 * origin..origin + length in z (Plot.isInDev). The codespace is only included in dev mode.
	 */
	public static View viewFor(String mode, int originX, int originZ, String size) {
		Dims d = size == null ? null : SIZES.get(size);
		if (d == null || mode == null) return null;
		boolean dev = mode.equals("Dev");
		if (!dev && !mode.equals("Play") && !mode.equals("Build")) return null;
		int minX = (dev ? originX - d.codeWidth() : originX) - PAD;
		int maxX = originX + d.size() + PAD;
		int minZ = originZ - PAD;
		int maxZ = originZ + Math.max(d.size(), dev ? d.codeLength() : 0) + PAD;
		return new View(minX, maxX, minZ, maxZ);
	}

	/** Size for a plot width (border or measurement): 50/100/300/1000, with some tolerance; otherwise null. */
	public static String sizeFromWidth(int width) {
		for (var e : SIZES.entrySet()) {
			if (Math.abs(width - e.getValue().size()) <= 3) return e.getKey();
		}
		return null;
	}

	/** The world border as a box (plus margin), only when it is plot-sized (not the default 60 million). */
	static View borderView(Level level) {
		WorldBorder wb = level.getWorldBorder();
		double w = wb.getMaxX() - wb.getMinX(), d = wb.getMaxZ() - wb.getMinZ();
		if (w < 8 || d < 8 || w > 1300 || d > 1300) return null;
		return new View((int) Math.floor(wb.getMinX()) - PAD, (int) Math.ceil(wb.getMaxX()) + PAD,
				(int) Math.floor(wb.getMinZ()) - PAD, (int) Math.ceil(wb.getMaxZ()) + PAD);
	}

	/** Chat message from DF: the node, and (without CodeClient) the mode. */
	static void onGameMessage(net.minecraft.network.chat.Component message) {
		String text = message.getString();
		var m = NODE.matcher(text);
		if (m.find()) {
			// "Private Node 34" is a different server than "Node 34"
			node = (m.group(1) != null ? "p" : "") + m.group(2);
			setChatMode(null);
		} else if (text.contains("Joined game:")) {
			setChatMode("Play");
		} else if (text.contains("You are now in dev mode")) {
			setChatMode("Dev");
		} else if (text.contains("You are now in build mode")) {
			setChatMode("Build");
		}
	}

	// Without CodeClient: mode from chat. A new world (other node, spawn) resets it.
	private static volatile String chatMode;
	private static volatile Object chatSession = new Object();
	private static Object chatLevel;

	/** Also remembers which world the message arrived in: a later world change resets the mode. */
	private static void setChatMode(String mode) {
		chatMode = mode;
		chatSession = new Object();
		chatLevel = Minecraft.getInstance().level;
	}

	private static CodeClientBridge.Info chatInfo(Minecraft mc) {
		if (mc.level != chatLevel) setChatMode(null);
		String mode = chatMode;
		return mode == null ? null : new CodeClientBridge.Info(mode, null, null, null, null, chatSession);
	}

	// ---- client tick ----

	private static Level visitLevel;
	private static Integer visitPlotId;
	private static Geometry observed;
	/** The last plot box the player actually stood in. */
	private static View confirmed;
	/** How far outside a confirmed plot the player may be (border push-back, knockback) before it is dropped. */
	private static final int NEAR = 8;

	private static boolean near(View v, int x, int z) {
		return x >= v.minX() - NEAR && x <= v.maxX() + NEAR && z >= v.minZ() - NEAR && z <= v.maxZ() + NEAR;
	}

	private static boolean contains(View box, int x, int z) {
		return box != null && box.containsBlock(x, z);
	}

	private static boolean matches(View box, int x, int z) {
		return box != null && (box.containsBlock(x, z) || box.equals(confirmed) && near(box, x, z));
	}

	private static void clearVisit() {
		observed = null;
		confirmed = null;
		visitPlotId = null;
		PlotDetect.reset();
	}

	private static Geometry liveGeometry(CodeClientBridge.Info plot, View border) {
		if (plot.x() != null && plot.z() != null && plot.size() != null && SIZES.containsKey(plot.size())) {
			return new Geometry(plot.x(), plot.z(), plot.size(), "CodeClient");
		}
		if (border == null) return null;
		String width = sizeFromWidth(border.maxX() - border.minX() - 2 * PAD);
		String depth = sizeFromWidth(border.maxZ() - border.minZ() - 2 * PAD);
		return width != null && width.equals(depth)
				? new Geometry(border.minX() + PAD, border.minZ() + PAD, width, "border") : null;
	}

	static void tick(Minecraft mc) {
		if (mc.level != visitLevel) {
			visitLevel = mc.level;
			clearVisit();
		}
		View next = null;
		String state;
		if (!enabled) {
			state = "off (/dfoptimizer plotfilter on turns it back on)";
			summary = "";
		} else if (mc.level == null || mc.player == null) {
			state = "no world";
			summary = "not in a world";
		} else if (!Codespace.onDiamondFire()) {
			state = "not on DiamondFire";
			summary = "not on DiamondFire";
		} else {
			CodeClientBridge.Info p = CodeClientBridge.available() ? CodeClientBridge.read() : chatInfo(mc);
			var hook = debugTick;
			if (hook != null) hook.accept(mc, p == null ? "lobby" : p.mode());
			if (p == null) {
				clearVisit();
				state = "not on a plot";
				summary = "not on a plot";
			} else {
				if (p.id() != null && !Objects.equals(p.id(), visitPlotId)) {
					clearVisit();
					visitPlotId = p.id();
				}
				int px = mc.player.getBlockX(), pz = mc.player.getBlockZ();
				String mode = p.mode();
				View border = borderView(mc.level);
				Geometry geometry = liveGeometry(p, border);
				if (geometry == null || !matches(geometry.view(mode), px, pz)) {
					geometry = observed != null && matches(observed.view(mode), px, pz) ? observed : null;
				}
				if (geometry == null && !matches(border, px, pz)) {
					PlotDetect.Bounds found = PlotDetect.current(mc, mode, p.handle());
					if (found != null) {
						Geometry detected = new Geometry(found.x(), found.z(), found.size(), found.source());
						if (matches(detected.view(mode), px, pz)) geometry = detected;
					}
				}
				next = geometry != null ? geometry.view(mode) : matches(border, px, pz) ? border : null;
				if (contains(next, px, pz)) {
					observed = geometry;
					confirmed = next;
				}
				if (next == null) {
					state = mode + ": plot bounds unknown, nothing hidden";
					summary = "plot not detected yet, nothing hidden";
				} else {
					summary = "showing only this plot" + ("Dev".equals(mode) ? " and your codespace" : "");
					String source = geometry == null ? "border" : geometry.size() + " (" + geometry.source() + ")";
					state = String.format("%s on node %s, %s: visible x %d..%d, z %d..%d",
							mode, node, source, next.minX(), next.maxX(), next.minZ(), next.maxZ());
				}
			}
		}

		if (!state.equals(lastState)) {
			DFOptimizerClient.LOG.info("Plot filter: {}", state);
			lastState = state;
		}
		if (!Objects.equals(next, view)) {
			view = next;
			// sections on the edge were meshed with the old box: rebuild them, and search again
			SodiumCompat.rebuildAround(mc);
			SodiumCompat.scheduleTerrainUpdate();
		}

		ticksWithView = next == null ? 0 : ticksWithView + 1;
		if (ticksWithView == 100) {
			if (!SodiumCompat.LOADED && !warnedNoSodium) {
				warnedNoSodium = true;
				DFOptimizerClient.LOG.info("Plot filter: Sodium not installed, hiding terrain through the vanilla renderer");
			} else if (SodiumCompat.LOADED && !sodiumHookSeen && !warnedHook) {
				warnedHook = true;
				DFOptimizerClient.LOG.warn("Plot filter: the Sodium hook (OcclusionCuller.visitNode) is not active, different Sodium version? "
						+ "Terrain outside the plot is still drawn; block entities are still hidden.");
			}
		}
	}

	public static String summary() {
		return summary;
	}

	public static boolean enabled() {
		return enabled;
	}

	public static void setEnabled(boolean on) {
		if (enabled == on) return;
		enabled = on;
		save();
	}

	/** Only set by a local debug build (src/debug): receives the mode every tick. */
	public static volatile java.util.function.BiConsumer<Minecraft, String> debugTick;

	// ---- config ----

	static void load() {
		Path file = config();
		boolean migrate = false;
		if (!Files.exists(file)) {
			// One-time import of settings from the pre-release name.
			Path old = file.resolveSibling("blockdrift-chests.json");
			if (!Files.exists(old)) return;
			DFOptimizerClient.LOG.info("Migrating settings from {}", old.getFileName());
			file = old;
			migrate = true;
		}
		try (Reader r = Files.newBufferedReader(file)) {
			JsonObject o = GSON.fromJson(r, JsonObject.class);
			if (o == null) return;
			if (o.has("plotFilter")) enabled = o.get("plotFilter").getAsBoolean();
			if (o.has("fastChests")) DFOptimizerClient.loadFastChests(o.get("fastChests").getAsBoolean());
			if (o.has("signTextDistance")) DFOptimizerClient.loadSignTextDistance(o.get("signTextDistance").getAsInt());
		} catch (Exception e) {
			DFOptimizerClient.LOG.warn("Could not read {}, using defaults: {}", file, e.toString());
		}
		if (migrate) save();
	}

	static void save() {
		JsonObject o = new JsonObject();
		o.addProperty("plotFilter", enabled);
		o.addProperty("fastChests", DFOptimizerClient.fastChests());
		o.addProperty("signTextDistance", DFOptimizerClient.signTextDistance());
		Path file = config();
		try {
			Files.createDirectories(file.getParent());
			try (Writer w = Files.newBufferedWriter(file)) {
				GSON.toJson(o, w);
			}
		} catch (Exception e) {
			DFOptimizerClient.LOG.warn("Could not write {}: {}", file, e.toString());
		}
	}
}
