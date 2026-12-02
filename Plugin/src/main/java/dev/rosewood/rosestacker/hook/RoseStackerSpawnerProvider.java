package dev.rosewood.rosestacker.hook;

import dev.rosewood.rosestacker.utils.ItemUtils;
import net.brcdev.shopgui.spawner.external.provider.ExternalSpawnerProvider;
import org.bukkit.entity.EntityType;
import org.bukkit.inventory.ItemStack;

public class RoseStackerSpawnerProvider implements ExternalSpawnerProvider {

    @Override
    public String getName() {
        return "RoseStacker";
    }

    @Override
    public ItemStack getSpawnerItem(EntityType entityType) {
        return ItemUtils.getSpawnerAsStackedItemStack(entityType, 1);
    }

    @Override
    public EntityType getSpawnerEntityType(ItemStack itemStack) {
        return ItemUtils.getStackedItemEntityType(itemStack);
    }

}
