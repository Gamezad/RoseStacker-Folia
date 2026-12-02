package dev.rosewood.rosestacker.stack;

import dev.rosewood.rosegarden.utils.NMSUtil;
import dev.rosewood.rosegarden.utils.StringPlaceholders;
import dev.rosewood.rosestacker.RoseStacker;
import dev.rosewood.rosestacker.config.SettingKey;
import dev.rosewood.rosestacker.manager.LocaleManager;
import dev.rosewood.rosestacker.manager.StackSettingManager;
import dev.rosewood.rosestacker.nms.NMSAdapter;
import dev.rosewood.rosestacker.stack.settings.ItemStackSettings;
import dev.rosewood.rosestacker.utils.FoliaCompat;
import dev.rosewood.rosestacker.utils.StackerUtils;
import dev.rosewood.rosestacker.utils.ThreadUtils;
import java.util.concurrent.atomic.AtomicBoolean;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

public class StackedItem extends Stack<ItemStackSettings> implements Comparable<StackedItem> {

    private static final char MAGIC_AMPERSAND = '\uFDD0';
    private static final char MAGIC_LESS_THAN = '\uFDD1';
    private static final char MAGIC_POUND     = '\uFDD2';

    private int size;
    private volatile Item item;

    private ItemStackSettings stackSettings;
    private volatile String worldName;
    private volatile double x = Double.NaN, y = Double.NaN, z = Double.NaN;
    private volatile boolean positionInitialized;
    private final AtomicBoolean displayUpdatePending = new AtomicBoolean();

    public StackedItem(int size, Item item, boolean updateDisplay) {
        this.size = size;
        this.item = item;

        if (this.item != null) {
            this.stackSettings = RoseStacker.getInstance().getManager(StackSettingManager.class).getItemStackSettings(this.item);
            this.updatePositionSnapshot();

            if (updateDisplay)
                this.updateDisplay();
        }
    }

    public StackedItem(int size, Item item) {
        this(size, item, true);
    }

    public Item getItem() {
        return this.item;
    }

    public void updateItem() {
        Item item = (Item) Bukkit.getEntity(this.item.getUniqueId());
        if (item == null || item == this.item)
            return;

        if (!FoliaCompat.canUseEntity(item)) {
            // Folia: the new item may live in another region, re-run this on its owning region
            ThreadUtils.runSync(item, this::updateItem);
            return;
        }

        this.displayUpdatePending.set(false);
        this.item = item;
        this.positionInitialized = false;
        this.updatePositionSnapshot();
        this.updateDisplay();
    }

    public void increaseStackSize(int amount, boolean updateDisplay) {
        this.size += amount;
        if (updateDisplay)
            this.updateDisplay();
    }

    public void setStackSize(int size) {
        this.size = size;
        this.updateDisplay();
    }

    public int getAge() {
        return this.item.getTicksLived();
    }

    @Override
    public int getStackSize() {
        return this.size;
    }

    @Override
    public Location getLocation() {
        return this.item.getLocation();
    }

    @Override
    public void updateDisplay() {
        if (this.item == null)
            return;

        if (!FoliaCompat.canUseEntity(this.item)) {
            // Folia: item state may only be touched by the owning region
            ThreadUtils.runSync(this.item, this::updateDisplay);
            return;
        }

        ItemStack itemStack = this.item.getItemStack();
        itemStack.setAmount(Math.min(this.size, itemStack.getMaxStackSize()));

        if (itemStack.getType() == Material.AIR)
            return;

        this.item.setItemStack(itemStack);

        if (this.stackSettings == null || !this.stackSettings.isStackingEnabled() || !this.stackSettings.shouldDisplayTags()) {
            this.item.setCustomNameVisible(false);
            return;
        }

        String displayName = null;
        boolean hasCustomName = false;
        ItemMeta itemMeta = itemStack.getItemMeta();
        if (itemMeta != null) {
            if (itemMeta.hasDisplayName() && SettingKey.ITEM_DISPLAY_CUSTOM_NAMES.get()) {
                displayName = itemMeta.getDisplayName();
                hasCustomName = true;
            } else if (NMSUtil.getVersionNumber() >= 21 && itemMeta.hasItemName()) { // Support item_name component in 1.21+
                displayName = itemMeta.getItemName();
            }
        }

        if (displayName != null && !SettingKey.ITEM_DISPLAY_CUSTOM_NAMES_COLOR.get())
            displayName = ChatColor.stripColor(displayName);

        if (displayName == null)
            displayName = this.stackSettings.getDisplayName();

        displayName = displayName.replace('&', MAGIC_AMPERSAND).replace('<', MAGIC_LESS_THAN).replace('#', MAGIC_POUND);

        StringPlaceholders.Builder placeholdersBuilder = StringPlaceholders.builder()
                .add("amount", StackerUtils.formatNumber(this.getStackSize()))
                .add("name", displayName);

        if (SettingKey.ITEM_DISPLAY_DESPAWN_TIMER_PLACEHOLDER.get()) {
            String timer;
            if (NMSUtil.getVersionNumber() >= 18 && this.item.isUnlimitedLifetime()) {
                timer = "∞";
            } else {
                int despawnRate = NMSAdapter.getHandler().getItemDespawnRate(this.item);
                int ticksLeft = despawnRate - this.getAge();
                int secondsLeft = ticksLeft / 20;
                timer = String.format("%d:%02d", secondsLeft / 60, secondsLeft % 60);
            }
            placeholdersBuilder.add("timer", timer);
        }

        String displayString;
        if (this.getStackSize() > 1) {
            displayString = RoseStacker.getInstance().getManager(LocaleManager.class).getLocaleMessage("item-stack-display", placeholdersBuilder.build());
        } else {
            displayString = RoseStacker.getInstance().getManager(LocaleManager.class).getLocaleMessage("item-stack-display-single", placeholdersBuilder.build());
        }

        displayString = displayString.replace(MAGIC_AMPERSAND, '&').replace(MAGIC_LESS_THAN, '<').replace(MAGIC_POUND, '#');

        boolean displayTagsStackSize = this.size > 1 || SettingKey.ITEM_DISPLAY_TAGS_SINGLE.get();
        boolean displayTagsCustomNameAlways = SettingKey.ITEM_DISPLAY_CUSTOM_NAMES_ALWAYS.get() && hasCustomName;
        boolean displayTagsOnlyOverVanillaSize = !SettingKey.ITEM_DISPLAY_TAGS_ABOVE_VANILLA_STACK_SIZE.get() || this.size > itemStack.getMaxStackSize();
        boolean displayTagsCustomNameOnly = !SettingKey.ITEM_DISPLAY_CUSTOM_NAMES_ONLY.get() || hasCustomName;
        boolean displayTags = (displayTagsStackSize || displayTagsCustomNameAlways) && displayTagsOnlyOverVanillaSize && displayTagsCustomNameOnly;
        this.item.setCustomNameVisible(displayTags);
        NMSAdapter.getHandler().setCustomNameUncapped(this.item, displayString);
    }

    /**
     * Defers a display update to the next tick and coalesces repeated updates for this stack. Large item
     * drops can merge thousands of items into one stack in a single tick; updating its entity metadata for
     * every merge would turn an otherwise cheap merge into a burst of redundant NMS work.
     */
    public void updateDisplayLater() {
        Item item = this.item;
        if (item == null || !this.displayUpdatePending.compareAndSet(false, true))
            return;

        ThreadUtils.runSyncDelayed(item, () -> {
            this.displayUpdatePending.set(false);
            if (this.item == item && this.size > 0 && FoliaCompat.canUseEntity(item) && item.isValid())
                this.updateDisplay();
        }, 1L);
    }

    public String getLastKnownWorldName() {
        return this.worldName;
    }

    public double getLastKnownX() {
        return this.x;
    }

    public double getLastKnownY() {
        return this.y;
    }

    public double getLastKnownZ() {
        return this.z;
    }

    @Override
    public ItemStackSettings getStackSettings() {
        return this.stackSettings;
    }

    /**
     * Gets the StackedItem that two stacks should stack into
     *
     * @param stack2 the second StackedItem
     * @return a positive int if this stack should be preferred, or a negative int if the other should be preferred
     */
    @Override
    public int compareTo(StackedItem stack2) {
        Entity entity1 = this.getItem();
        Entity entity2 = stack2.getItem();

        if (this == stack2)
            return 0;

        if (SettingKey.ITEM_MERGE_INTO_NEWEST.get())
            return entity1.getTicksLived() < entity2.getTicksLived() ? 1 : -1;

        if (this.getStackSize() == stack2.getStackSize())
            return entity1.getTicksLived() > entity2.getTicksLived() ? 2 : -2;

        return this.getStackSize() > stack2.getStackSize() ? 1 : -1;
    }

    /**
     * Captures the last known item position for cross-thread proximity checks.
     */
    private void updatePositionSnapshot() {
        if (this.item == null || !FoliaCompat.canUseEntity(this.item))
            return;

        Location location = this.item.getLocation();
        this.x = location.getX();
        this.y = location.getY();
        this.z = location.getZ();
        this.worldName = location.getWorld() != null ? location.getWorld().getName() : null;
    }

    /**
     * @return true when the item moved since the last check; the first call returns true so new stacks are indexed
     */
    public boolean hasMoved() {
        if (this.item == null || !FoliaCompat.canUseEntity(this.item))
            return false;

        Location location = this.item.getLocation();
        String currentWorldName = location.getWorld() != null ? location.getWorld().getName() : null;
        boolean moved = !this.positionInitialized
                || location.getX() != this.x
                || location.getY() != this.y
                || location.getZ() != this.z
                || (this.worldName == null ? currentWorldName != null : !this.worldName.equals(currentWorldName));
        if (moved) {
            this.x = location.getX();
            this.y = location.getY();
            this.z = location.getZ();
            this.worldName = currentWorldName;
            this.positionInitialized = true;
        }
        return moved;
    }

}
