package dev.rosewood.rosestacker.event;

import dev.rosewood.rosestacker.stack.StackedEntity;
import org.bukkit.event.HandlerList;
import org.jetbrains.annotations.NotNull;

public class EntityUnstackEvent extends UnstackEvent<StackedEntity> {

    private static final HandlerList HANDLERS = new HandlerList();

    private final StackedEntity result;

    public EntityUnstackEvent(@NotNull StackedEntity original, @NotNull StackedEntity result) {
        super(original);

        this.result = result;
    }

    @NotNull
    public StackedEntity getResult() {
        return this.result;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }

}
