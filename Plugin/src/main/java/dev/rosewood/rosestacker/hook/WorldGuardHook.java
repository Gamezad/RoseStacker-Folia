package dev.rosewood.rosestacker.hook;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;

public class WorldGuardHook {

    private static Boolean enabled;

    public static boolean enabled() {
        if (enabled != null)
            return enabled;
        return enabled = Bukkit.getPluginManager().getPlugin("WorldGuard") != null;
    }

    public static void registerFlag() {
        if (!enabled())
            return;

        WorldGuardFlagHook.registerFlag();
    }

    public static void reset() {
        enabled = null;
    }

    public static boolean testLocation(Location location) {
        if (!enabled())
            return true;

        return WorldGuardFlagHook.testLocation(location);
    }

    public static boolean testCanDropExperience(Player player, Location location) {
        if (!enabled())
            return true;

        return WorldGuardFlagHook.testCanDropExperience(player, location);
    }

}
