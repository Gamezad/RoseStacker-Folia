package dev.rosewood.rosestacker.event;

import dev.rosewood.rosestacker.stack.StackedItem;
import org.bukkit.event.HandlerList;
import org.jetbrains.annotations.NotNull;

public class ItemStackEvent extends StackEvent<StackedItem> {

    private static final HandlerList HANDLERS = new HandlerList();

    private final StackedItem target;

    public ItemStackEvent(@NotNull StackedItem target, @NotNull StackedItem result) {
        super(result);

        this.target = target;
    }

    @NotNull
    public StackedItem getTarget() {
        return this.target;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }

}
