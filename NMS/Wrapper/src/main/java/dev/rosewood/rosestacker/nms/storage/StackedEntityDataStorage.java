package dev.rosewood.rosestacker.nms.storage;

import java.lang.ref.Reference;
import java.lang.ref.WeakReference;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.function.Consumer;
import java.util.function.Function;
import org.bukkit.entity.LivingEntity;

public abstract class StackedEntityDataStorage {

    private final StackedEntityDataStorageType type;
    protected Reference<LivingEntity> entity;

    public StackedEntityDataStorage(StackedEntityDataStorageType type, LivingEntity entity) {
        this.type = type;
        this.entity = new WeakReference<>(entity);
    }

    public StackedEntityDataStorageType getType() {
        return this.type;
    }

    public LivingEntity getEntity() {
        return this.entity.get();
    }

    public void updateEntity(LivingEntity entity) {
        this.entity = new WeakReference<>(entity);
    }

    public abstract void add(LivingEntity entity);

    public abstract void addAll(StackedEntityDataStorage stackedEntityDataStorage);

    public abstract void addClones(int amount);

    public abstract EntityDataEntry peek();

    public abstract EntityDataEntry pop();

    public abstract List<EntityDataEntry> pop(int amount);

    public abstract int size();

    public abstract boolean isEmpty();

    public abstract List<EntityDataEntry> getAll();

    public abstract byte[] serialize(int maxAmount);

    public byte[] serialize() {
        return this.serialize(Integer.MAX_VALUE);
    }

    public void forEach(Consumer<LivingEntity> consumer) {
        this.forEachCapped(Integer.MAX_VALUE, consumer);
    }

    public abstract void forEachCapped(int count, Consumer<LivingEntity> consumer);

    public void forEachTransforming(Function<LivingEntity, Boolean> function) {
        this.forEach(function::apply);
    }

    public abstract List<LivingEntity> removeIf(Function<LivingEntity, Boolean> function);

    public static <T> Queue<T> createBackingQueue() {
        return new LinkedBlockingQueue<>();
    }

}
