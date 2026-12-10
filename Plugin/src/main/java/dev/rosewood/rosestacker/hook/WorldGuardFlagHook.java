package dev.rosewood.rosestacker.hook;

import com.sk89q.worldedit.bukkit.BukkitAdapter;
import com.sk89q.worldguard.LocalPlayer;
import com.sk89q.worldguard.WorldGuard;
import com.sk89q.worldguard.bukkit.WorldGuardPlugin;
import com.sk89q.worldguard.protection.flags.Flag;
import com.sk89q.worldguard.protection.flags.Flags;
import com.sk89q.worldguard.protection.flags.StateFlag;
import com.sk89q.worldguard.protection.flags.registry.FlagConflictException;
import com.sk89q.worldguard.protection.flags.registry.FlagRegistry;
import com.sk89q.worldguard.protection.regions.RegionQuery;
import dev.rosewood.rosestacker.config.SettingKey;
import org.bukkit.Location;
import org.bukkit.entity.Player;

public class WorldGuardFlagHook {

    private static StateFlag flag;

    public static void registerFlag() {
        if (!SettingKey.MISC_WORLDGUARD_REGION.get())
            return;

        FlagRegistry registry = WorldGuard.getInstance().getFlagRegistry();
        Flag<?> existingFlag = registry.get("rosestacker");
        if (existingFlag instanceof StateFlag stateFlag) {

            flag = stateFlag;
            return;
        }

        if (existingFlag != null) {
            flag = null;
            return;
        }

        StateFlag newFlag = new StateFlag("rosestacker", true);
        try {
            registry.register(newFlag);
            flag = newFlag;
        } catch (FlagConflictException e) {
            Flag<?> registeredFlag = registry.get("rosestacker");
            flag = registeredFlag instanceof StateFlag stateFlag ? stateFlag : null;
        }
    }

    public static boolean testLocation(Location location) {
        if (!SettingKey.MISC_WORLDGUARD_REGION.get() || flag == null)
            return true;

        RegionQuery regionQuery = WorldGuard.getInstance().getPlatform().getRegionContainer().createQuery();
        return regionQuery.testState(BukkitAdapter.adapt(location), null, flag);
    }

    public static boolean testCanDropExperience(Player player, Location location) {
        return testFlag(player, location, Flags.EXP_DROPS);
    }

    private static boolean testFlag(Player player, Location location, StateFlag flag) {
        if (!SettingKey.MISC_WORLDGUARD_OBEY_FLAGS.get())
            return true;

        LocalPlayer localPlayer = player != null ? WorldGuardPlugin.inst().wrapPlayer(player) : null;
        if (localPlayer != null && WorldGuard.getInstance().getPlatform().getSessionManager().hasBypass(localPlayer, BukkitAdapter.adapt(location.getWorld())))
            return true;

        RegionQuery regionQuery = WorldGuard.getInstance().getPlatform().getRegionContainer().createQuery();
        return regionQuery.testState(BukkitAdapter.adapt(location), localPlayer, flag);
    }

}
