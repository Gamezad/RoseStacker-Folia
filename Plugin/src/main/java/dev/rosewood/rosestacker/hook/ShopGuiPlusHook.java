package dev.rosewood.rosestacker.hook;

import dev.rosewood.rosegarden.RosePlugin;
import dev.rosewood.rosestacker.manager.StackManager;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Collection;
import java.util.Iterator;
import java.util.Map;
import net.brcdev.shopgui.ShopGuiPlusApi;
import net.brcdev.shopgui.exception.api.ExternalSpawnerProviderNameConflictException;
import net.brcdev.shopgui.spawner.external.provider.ExternalSpawnerProvider;

public final class ShopGuiPlusHook {

    private static final String PROVIDER_NAME = "RoseStacker";
    private static RoseStackerSpawnerProvider registeredProvider;

    private ShopGuiPlusHook() {

    }

    /**
     * Registers the spawner provider with ShopGuiPlus
     *
     * @param rosePlugin The plugin instance
     */
    public static synchronized void setupSpawners(RosePlugin rosePlugin) {
        Object spawnerManager = getSpawnerManager();
        if (spawnerManager == null)
            return;

        // ShopGUI+ exposes registration but no matching unregister method. Remove a provider left by
        // an earlier PlugMan classloader before trying to register this instance.
        removeProviders(spawnerManager, null);

        if (!rosePlugin.getManager(StackManager.class).isSpawnerStackingEnabled())
            return;

        RoseStackerSpawnerProvider provider = new RoseStackerSpawnerProvider();
        try {
            ShopGuiPlusApi.registerSpawnerProvider(provider);
            registeredProvider = provider;
        } catch (ExternalSpawnerProviderNameConflictException e) {
            rosePlugin.getLogger().warning("Could not register the ShopGUI+ spawner provider: " + e.getMessage());
        }
    }

    /**
     * Removes the provider reference from ShopGUI+ before RoseStacker's classloader is unloaded.
     *
     * @param rosePlugin The plugin instance, used for logging cleanup failures
     */
    public static synchronized void teardown(RosePlugin rosePlugin) {
        RoseStackerSpawnerProvider provider = registeredProvider;
        if (provider == null)
            return;

        try {
            Object spawnerManager = getSpawnerManager();
            if (spawnerManager != null)
                removeProviders(spawnerManager, provider);
        } catch (Throwable e) {
            rosePlugin.getLogger().warning("Could not unregister the ShopGUI+ spawner provider; it may retain RoseStacker's classloader: " + e.getMessage());
        } finally {
            registeredProvider = null;
        }
    }

    private static Object getSpawnerManager() {
        try {
            return ShopGuiPlusApi.getPlugin() != null ? ShopGuiPlusApi.getPlugin().getSpawnerManager() : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void removeProviders(Object spawnerManager, RoseStackerSpawnerProvider target) {
        for (Class<?> current = spawnerManager.getClass(); current != null && current != Object.class; current = current.getSuperclass()) {
            for (Field field : current.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers()) || field.isSynthetic())
                    continue;

                try {
                    field.setAccessible(true);
                    Object value = field.get(spawnerManager);
                    if (value instanceof Map<?, ?> map) {
                        for (Iterator<?> iterator = map.entrySet().iterator(); iterator.hasNext();) {
                            Object entryObject = iterator.next();
                            if (entryObject instanceof Map.Entry<?, ?> entry && isRoseStackerProvider(entry.getValue(), target))
                                iterator.remove();
                        }
                    } else if (value instanceof Collection<?> collection) {
                        for (Iterator<?> iterator = collection.iterator(); iterator.hasNext();) {
                            if (isRoseStackerProvider(iterator.next(), target))
                                iterator.remove();
                        }
                    }
                } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
                    // ShopGUI+ does not expose provider removal publicly; try any other provider registry fields.
                }
            }
        }
    }

    private static boolean isRoseStackerProvider(Object candidate, RoseStackerSpawnerProvider target) {
        if (candidate == target)
            return true;

        if (target != null || !(candidate instanceof ExternalSpawnerProvider provider))
            return false;

        try {
            return PROVIDER_NAME.equalsIgnoreCase(provider.getName());
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }

}
