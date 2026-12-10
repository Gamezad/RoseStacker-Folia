package dev.rosewood.rosestacker.utils;

import dev.rosewood.rosegarden.utils.NMSUtil;
import dev.rosewood.rosestacker.RoseStacker;
import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;

public final class FoliaCompat {

    private static final boolean FOLIA = NMSUtil.isFolia();
    private static final String REGIONS_TICKING_PROPERTY = "dev.rosewood.rosestacker.folia.regions-ticking";
    private static volatile boolean regionsTicking = FOLIA && isRegionsTickingPropertySet();

    private FoliaCompat() {

    }

    public static boolean isFolia() {
        return FOLIA;
    }

    public static void markRegionsTicking() {
        regionsTicking = true;
        try {

            System.setProperty(REGIONS_TICKING_PROPERTY, "true");
        } catch (SecurityException ignored) {

        }
    }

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

    public static boolean canUseEntity(Entity entity) {
        if (!FOLIA || entity == null)
            return true;

        if (!isRegionsTicking())
            return true;

        RoseStacker roseStacker = RoseStacker.getInstance();
        return roseStacker != null && roseStacker.getScheduler().isEntityThread(entity);
    }

    public static boolean canUseLocation(Location location) {
        if (!FOLIA || location == null || location.getWorld() == null)
            return true;

        if (!isRegionsTicking())
            return true;

        RoseStacker roseStacker = RoseStacker.getInstance();
        return roseStacker != null && roseStacker.getScheduler().isLocationThread(location);
    }

    public static boolean canUseBlock(Block block) {
        if (!FOLIA || block == null || !isRegionsTicking())
            return true;

        RoseStacker roseStacker = RoseStacker.getInstance();
        return roseStacker != null && roseStacker.getScheduler().isLocationThread(block.getLocation());
    }

}
