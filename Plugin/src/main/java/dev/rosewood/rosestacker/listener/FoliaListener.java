package dev.rosewood.rosestacker.listener;

import dev.rosewood.rosegarden.RosePlugin;
import dev.rosewood.rosestacker.manager.StackManager;
import dev.rosewood.rosestacker.utils.FoliaCompat;
import io.papermc.paper.threadedregions.RegionizedServerInitEvent;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;

public class FoliaListener implements Listener {

    private final RosePlugin rosePlugin;

    public FoliaListener(RosePlugin rosePlugin) {
        this.rosePlugin = rosePlugin;
    }

    @EventHandler
    public void onRegionizedServerInit(RegionizedServerInitEvent event) {
        FoliaCompat.markRegionsTicking();

        StackManager stackManager = this.rosePlugin.getManager(StackManager.class);
        if (stackManager != null)
            stackManager.backfillChunkMaintenance();

        this.rosePlugin.getLogger().info("Folia region threading is active; RoseStacker is scheduling stack work per region.");
    }

}
