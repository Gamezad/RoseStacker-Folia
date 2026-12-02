package dev.rosewood.rosestacker.hook;

import com.bgsoftware.wildchests.api.WildChestsAPI;
import com.bgsoftware.wildchests.api.handlers.ProvidersManager;
import com.bgsoftware.wildchests.api.hooks.StackerProvider;
import dev.rosewood.rosestacker.api.RoseStackerAPI;
import dev.rosewood.rosestacker.stack.StackedItem;
import java.lang.reflect.Field;
import java.util.logging.Logger;
import org.bukkit.entity.Item;

public class WildChestsStackerProvider implements StackerProvider {

    private static final String DEFAULT_PROVIDER_CLASS = "com.bgsoftware.wildchests.hooks.StackerProvider_Default";
    private static WildChestsStackerProvider registeredProvider;
    private static StackerProvider previousProvider;

    public static synchronized void register() {
        ProvidersManager providers = WildChestsAPI.getInstance().getProviders();
        if (registeredProvider != null && getCurrentProvider(providers) == registeredProvider)
            return;

        previousProvider = getCurrentProvider(providers);
        registeredProvider = new WildChestsStackerProvider();
        providers.setStackerProvider(registeredProvider);
    }

    /**
     * Restores WildChests' previous provider, or its own built-in default if the previous provider
     * belonged to a RoseStacker classloader that is being unloaded.
     *
     * @param logger the logger used to report cleanup failures
     */
    public static synchronized void unregister(Logger logger) {
        WildChestsStackerProvider provider = registeredProvider;
        if (provider == null)
            return;

        try {
            ProvidersManager providers = WildChestsAPI.getInstance().getProviders();
            StackerProvider currentProvider = getCurrentProvider(providers);
            if (currentProvider != null && currentProvider != provider)
                return; // Another integration replaced us; do not overwrite it.

            StackerProvider fallback = previousProvider;
            if (isRoseStackerProvider(fallback))
                fallback = null;
            if (fallback == null)
                fallback = createDefaultProvider(providers);

            if (fallback != null)
                providers.setStackerProvider(fallback);
            else
                logger.warning("Could not restore WildChests' default stacker provider; it may retain RoseStacker's classloader");
        } catch (Throwable e) {
            logger.warning("Could not unregister the WildChests stacker provider; it may retain RoseStacker's classloader: " + e.getMessage());
        } finally {
            registeredProvider = null;
            previousProvider = null;
        }
    }

    private static StackerProvider getCurrentProvider(ProvidersManager providers) {
        for (Class<?> current = providers.getClass(); current != null && current != Object.class; current = current.getSuperclass()) {
            for (Field field : current.getDeclaredFields()) {
                if (!StackerProvider.class.isAssignableFrom(field.getType()))
                    continue;

                try {
                    field.setAccessible(true);
                    Object value = field.get(providers);
                    if (value instanceof StackerProvider stackerProvider)
                        return stackerProvider;
                } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
                    // The API has no getter; try other implementation fields.
                }
            }
        }

        return null;
    }

    private static StackerProvider createDefaultProvider(ProvidersManager providers) {
        try {
            ClassLoader wildChestsClassLoader = providers.getClass().getClassLoader();
            Class<?> providerClass = Class.forName(DEFAULT_PROVIDER_CLASS, true, wildChestsClassLoader);
            return (StackerProvider) providerClass.getDeclaredConstructor().newInstance();
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    private static boolean isRoseStackerProvider(StackerProvider provider) {
        if (provider == null)
            return false;

        String className = provider.getClass().getName();
        return className.equals(WildChestsStackerProvider.class.getName()) || className.contains("RoseStacker");
    }

    @Override
    public int getItemAmount(Item item) {
        StackedItem stackedItem = RoseStackerAPI.getInstance().getStackedItem(item);
        return stackedItem != null ? stackedItem.getStackSize() : item.getItemStack().getAmount();
    }

    @Override
    public void setItemAmount(Item item, int amount) {
        StackedItem stackedItem = RoseStackerAPI.getInstance().getStackedItem(item);
        if (stackedItem != null) {
            stackedItem.setStackSize(amount);
        } else {
            item.getItemStack().setAmount(amount);
        }
    }

}
