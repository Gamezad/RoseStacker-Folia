package dev.rosewood.rosestacker.utils;

import dev.rosewood.rosegarden.utils.NMSUtil;
import dev.rosewood.rosestacker.RoseStacker;
import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;

/**
 * Central helper for Folia region-threading checks.
 * <p>
 * On Folia, world state (entities, blocks, chunks) may only be read or modified from the region
 * thread that owns it. All Folia-specific behavior in this plugin is gated behind {@link #isFolia()}
 * so Paper/Spigot servers keep their original behavior and never link against Folia-only APIs.
 * <p>
 * The scheduler itself is provided by RoseGarden, which already routes {@code runTaskAtEntity} /
 * {@code runTaskAtLocation} to Folia's EntityScheduler / RegionScheduler when Folia is detected.
 *
 * @author Esophose
 */
public final class FoliaCompat {

    private static final boolean FOLIA = NMSUtil.isFolia();
    private static final String REGIONS_TICKING_PROPERTY = "dev.rosewood.rosestacker.folia.regions-ticking";
    private static volatile boolean regionsTicking = FOLIA && isRegionsTickingPropertySet();

    private FoliaCompat() {

    }

    /**
     * @return true if the server is running Folia
     */
    public static boolean isFolia() {
        return FOLIA;
    }

    /**
     * Marks that the server has reached the point where regions may tick in parallel.
     * Set from {@code io.papermc.paper.threadedregions.RegionizedServerInitEvent}, which Folia fires
     * after plugin startup but before region threads start.
     */
    public static void markRegionsTicking() {
        regionsTicking = true;
        try {
            // RegionizedServerInitEvent is only fired once per server process. Persist this runtime
            // state outside this plugin classloader so a PlugMan unload/reload can recognize that the
            // server is already region-ticking before its new listener has a chance to receive the event.
            System.setProperty(REGIONS_TICKING_PROPERTY, "true");
        } catch (SecurityException ignored) {
            // The live tick-thread check below still covers a plugin loaded from a running region.
        }
    }

    /**
     * @return true if Folia regions may be ticking in parallel (plugin startup work is still single threaded before this)
     */
    public static boolean isRegionsTicking() {
        if (!regionsTicking && FOLIA && isFoliaTickThread())
            markRegionsTicking();

        return regionsTicking;
    }

    private static boolean isRegionsTickingPropertySet() {
        try {
            return Boolean.parseBoolean(System.getProperty(REGIONS_TICKING_PROPERTY, "false"));
        } catch (SecurityException ignored) {
            return false;
        }
    }

    private static boolean isFoliaTickThread() {
        for (Class<?> threadClass = Thread.currentThread().getClass(); threadClass != null; threadClass = threadClass.getSuperclass()) {
            String className = threadClass.getName();
            if (className.equals("ca.spottedleaf.moonrise.common.util.TickThread")
                    || className.equals("io.papermc.paper.threadedregions.TickThread"))
                return true;
        }

        return false;
    }

    /**
     * Checks whether the current thread is allowed to directly touch the given entity's world state.
     * Always true on non-Folia servers to preserve original behavior.
     *
     * @param entity the entity to check, may be null
     * @return true if the current thread may read/mutate the entity directly
     */
    public static boolean canUseEntity(Entity entity) {
        if (!FOLIA || entity == null)
            return true;

        if (!isRegionsTicking())
            return true; // Startup is single threaded until the region threads start ticking

        RoseStacker roseStacker = RoseStacker.getInstance();
        return roseStacker != null && roseStacker.getScheduler().isEntityThread(entity);
    }

    /**
     * Checks whether the current thread is allowed to directly touch world state at the given location.
     * Always true on non-Folia servers to preserve original behavior.
     *
     * @param location the location to check, may be null
     * @return true if the current thread may read/mutate blocks and entities at the location directly
     */
    public static boolean canUseLocation(Location location) {
        if (!FOLIA || location == null || location.getWorld() == null)
            return true;

        if (!isRegionsTicking())
            return true; // Startup is single threaded until the region threads start ticking

        RoseStacker roseStacker = RoseStacker.getInstance();
        return roseStacker != null && roseStacker.getScheduler().isLocationThread(location);
    }

    /**
     * Checks whether the current thread is allowed to directly touch the given block's world state.
     * Always true on non-Folia servers to preserve original behavior.
     *
     * @param block the block to check, may be null
     * @return true if the current thread may read/mutate the block directly
     */
    public static boolean canUseBlock(Block block) {
        if (!FOLIA || block == null || !isRegionsTicking())
            return true;

        RoseStacker roseStacker = RoseStacker.getInstance();
        return roseStacker != null && roseStacker.getScheduler().isLocationThread(block.getLocation());
    }

}
