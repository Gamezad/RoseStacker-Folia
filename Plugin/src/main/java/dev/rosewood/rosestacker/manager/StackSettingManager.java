package dev.rosewood.rosestacker.manager;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.rosewood.rosegarden.RosePlugin;
import dev.rosewood.rosegarden.compatibility.CompatibilityAdapter;
import dev.rosewood.rosegarden.config.CommentedFileConfiguration;
import dev.rosewood.rosegarden.manager.Manager;
import dev.rosewood.rosestacker.config.SettingKey;
import dev.rosewood.rosestacker.nms.NMSAdapter;
import dev.rosewood.rosestacker.nms.spawner.SpawnerType;
import dev.rosewood.rosestacker.stack.settings.BlockStackSettings;
import dev.rosewood.rosestacker.stack.settings.EntityStackSettings;
import dev.rosewood.rosestacker.stack.settings.ItemStackSettings;
import dev.rosewood.rosestacker.stack.settings.SpawnerStackSettings;
import dev.rosewood.rosestacker.stack.settings.conditions.spawner.ConditionTags;
import dev.rosewood.rosestacker.utils.ItemUtils;
import dev.rosewood.rosestacker.utils.StackerUtils;
import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.CreatureSpawner;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Item;
import org.bukkit.entity.LivingEntity;
import org.bukkit.permissions.Permission;
import org.bukkit.plugin.PluginManager;

public class StackSettingManager extends Manager {

    private final Map<Material, BlockStackSettings> blockSettings;
    private final Map<EntityType, EntityStackSettings> entitySettings;
    private final Map<Material, ItemStackSettings> itemSettings;
    private final Map<SpawnerType, SpawnerStackSettings> spawnerSettings;

    public StackSettingManager(RosePlugin rosePlugin) {
        super(rosePlugin);

        this.blockSettings = new LinkedHashMap<>();
        this.entitySettings = new LinkedHashMap<>();
        this.itemSettings = new LinkedHashMap<>();
        this.spawnerSettings = new LinkedHashMap<>();
    }

    @Override
    public void reload() {

        File blockSettingsFile = this.getBlockSettingsFile();
        File entitySettingsFile = this.getEntitySettingsFile();
        File itemSettingsFile = this.getItemSettingsFile();
        File spawnerSettingsFile = this.getSpawnerSettingsFile();

        AtomicBoolean saveBlockSettingsFile = new AtomicBoolean(false);
        AtomicBoolean saveEntitySettingsFile = new AtomicBoolean(false);
        AtomicBoolean saveItemSettingsFile = new AtomicBoolean(false);
        AtomicBoolean saveSpawnerSettingsFile = new AtomicBoolean(false);

        CommentedFileConfiguration blockSettingsConfiguration = CommentedFileConfiguration.loadConfiguration(blockSettingsFile);
        StackerUtils.getPossibleStackableBlockMaterials().forEach(x -> {
            BlockStackSettings blockStackSettings = new BlockStackSettings(blockSettingsConfiguration, x);
            this.blockSettings.put(x, blockStackSettings);
            if (blockStackSettings.hasChanges())
                saveBlockSettingsFile.set(true);
        });

        CommentedFileConfiguration entitySettingsConfiguration = CommentedFileConfiguration.loadConfiguration(entitySettingsFile);
        try (InputStream entityDataStream = this.getClass().getResourceAsStream("/entity_data.json");
             Reader entityDataReader = new InputStreamReader(entityDataStream)) {
            JsonParser jsonParser = new JsonParser();
            JsonObject jsonObject = jsonParser.parse(entityDataReader).getAsJsonObject();

            Set<String> invalidKeys = new TreeSet<>();
            TreeSet<Map.Entry<String, JsonElement>> entries = new TreeSet<>(Entry.comparingByKey());
            entries.addAll(jsonObject.entrySet());
            entries.forEach(entry -> {
                String name = entry.getKey();
                EntityType entityType;
                try {
                    entityType = EntityType.valueOf(name);
                } catch (Exception e) {
                    JsonObject entityObject = entry.getValue().getAsJsonObject();
                    if (entityObject.has("alternate_id")) {
                        String alternateId = entityObject.get("alternate_id").getAsString();
                        try {
                            entityType = EntityType.valueOf(alternateId);
                        } catch (Exception e2) {
                            invalidKeys.add(name);
                            return;
                        }
                    } else {
                        invalidKeys.add(name);
                        return;
                    }
                }

                EntityStackSettings entityStackSetting = new EntityStackSettings(entitySettingsConfiguration, entry.getValue().getAsJsonObject(), entityType);
                this.entitySettings.put(entityType, entityStackSetting);
                if (entityStackSetting.hasChanges())
                    saveEntitySettingsFile.set(true);
            });

            if (!invalidKeys.isEmpty())
                this.rosePlugin.getLogger().info("Ignored loading stack settings for unknown entities: " + invalidKeys);

            if (SettingKey.ENTITY_DISABLE_ALL_MOB_AI.get()) {

                List<String> overridden = this.entitySettings.entrySet().stream()
                        .filter(x -> !x.getValue().isMobAIDisabled())
                        .map(x -> x.getKey().name())
                        .sorted()
                        .collect(Collectors.toList());
                if (!overridden.isEmpty()) {
                    String listed = overridden.size() > 15
                            ? String.join(", ", overridden.subList(0, 15)) + " and " + (overridden.size() - 15) + " more"
                            : String.join(", ", overridden);
                    this.rosePlugin.getLogger().warning("global-entity-settings.disable-all-mob-ai is true, but "
                            + listed + " have 'disable-all-mob-ai: false' set in entity_settings.yml and keep their AI. "
                            + "Set those to 'default' to use the global setting instead.");
                }
            }
        } catch (Exception e) {
            e.printStackTrace();
        }

        CommentedFileConfiguration itemSettingsConfiguration = CommentedFileConfiguration.loadConfiguration(itemSettingsFile);
        Stream.of(Material.values()).sorted(Comparator.comparing(Enum::name)).forEach(x -> {
            ItemStackSettings itemStackSettings = new ItemStackSettings(itemSettingsConfiguration, x);
            this.itemSettings.put(x, itemStackSettings);
            if (itemStackSettings.hasChanges())
                saveItemSettingsFile.set(true);
        });

        boolean addSpawnerHeaderComments = !spawnerSettingsFile.exists();
        CommentedFileConfiguration spawnerSettingsConfiguration = CommentedFileConfiguration.loadConfiguration(spawnerSettingsFile);
        if (addSpawnerHeaderComments) {
            saveSpawnerSettingsFile.set(true);
            Map<String, String> conditionTags = ConditionTags.getTagDescriptionMap();
            spawnerSettingsConfiguration.addComments("Available Spawn Requirements:", "");
            for (Entry<String, String> entry : conditionTags.entrySet()) {
                String tag = entry.getKey();
                String description = entry.getValue();
                spawnerSettingsConfiguration.addComments(tag + " - " + description);
            }

            spawnerSettingsConfiguration.addComments(
                    "",
                    "Valid Blocks: https://hub.spigotmc.org/javadocs/spigot/org/bukkit/Material.html",
                    "Valid Biomes: https://hub.spigotmc.org/javadocs/spigot/org/bukkit/block/Biome.html",
                    "",
                    "Want to remove all requirements? Set the value to the following:",
                    "spawn-requirements: []",
                    "",
                    "If on 1.21.3+, tooltip-style can be set to a namespaced key to change the item tooltip style."
            );
        }

        TreeSet<SpawnerType> spawnerTypes = new TreeSet<>(Comparator.comparing(SpawnerType::getEnumName));
        if (NMSAdapter.getHandler().supportsEmptySpawners())
            spawnerTypes.add(SpawnerType.empty());
        this.entitySettings.keySet().forEach(x -> spawnerTypes.add(SpawnerType.of(x)));
        spawnerTypes.forEach(spawnerType -> {
            SpawnerStackSettings spawnerStackSettings = new SpawnerStackSettings(spawnerSettingsConfiguration, spawnerType);
            this.spawnerSettings.put(spawnerType, spawnerStackSettings);
            if (spawnerStackSettings.hasChanges())
                saveSpawnerSettingsFile.set(true);
        });

        if (saveBlockSettingsFile.get())
            blockSettingsConfiguration.save(blockSettingsFile, true);
        if (saveEntitySettingsFile.get())
            entitySettingsConfiguration.save(entitySettingsFile, true);
        if (saveItemSettingsFile.get())
            itemSettingsConfiguration.save(itemSettingsFile, true);
        if (saveSpawnerSettingsFile.get())
            spawnerSettingsConfiguration.save(spawnerSettingsFile, true);

        PluginManager pluginManager = Bukkit.getPluginManager();

        List<Permission> silktouch = new ArrayList<>();
        List<Permission> nosilk = new ArrayList<>();
        List<Permission> spawnerplace = new ArrayList<>();
        List<Permission> spawnerconvert = new ArrayList<>();

        for (EntityType entityType : this.entitySettings.keySet()) {
            String type = entityType.getKey().getKey();
            silktouch.add(new Permission("rosestacker.silktouch." + type));
            nosilk.add(new Permission("rosestacker.nosilk." + type));
            spawnerplace.add(new Permission("rosestacker.spawnerplace." + type));
            spawnerconvert.add(new Permission("rosestacker.spawnerconvert." + type));
        }

        silktouch.forEach(permission -> this.registerPermissionIfMissing(pluginManager, permission));
        this.registerPermissionIfMissing(pluginManager, new Permission("rosestacker.silktouch.*", silktouch.stream().collect(Collectors.toMap(Permission::getName, x -> true))));

        nosilk.forEach(permission -> this.registerPermissionIfMissing(pluginManager, permission));
        this.registerPermissionIfMissing(pluginManager, new Permission("rosestacker.nosilk.*", nosilk.stream().collect(Collectors.toMap(Permission::getName, x -> true))));

        spawnerplace.forEach(permission -> this.registerPermissionIfMissing(pluginManager, permission));
        this.registerPermissionIfMissing(pluginManager, new Permission("rosestacker.spawnerplace.*", spawnerplace.stream().collect(Collectors.toMap(Permission::getName, x -> true))));

        spawnerconvert.forEach(permission -> this.registerPermissionIfMissing(pluginManager, permission));
        this.registerPermissionIfMissing(pluginManager, new Permission("rosestacker.spawnerconvert.*", spawnerconvert.stream().collect(Collectors.toMap(Permission::getName, x -> true))));
    }

    private void registerPermissionIfMissing(PluginManager pluginManager, Permission permission) {
        if (pluginManager.getPermission(permission.getName()) == null)
            pluginManager.addPermission(permission);
    }

    @Override
    public void disable() {
        this.blockSettings.clear();
        this.entitySettings.clear();
        this.itemSettings.clear();
        this.spawnerSettings.clear();
    }

    public File getBlockSettingsFile() {
        return new File(this.rosePlugin.getDataFolder(), "block_settings.yml");
    }

    public File getEntitySettingsFile() {
        return new File(this.rosePlugin.getDataFolder(), "entity_settings.yml");
    }

    public File getItemSettingsFile() {
        return new File(this.rosePlugin.getDataFolder(), "item_settings.yml");
    }

    public File getSpawnerSettingsFile() {
        return new File(this.rosePlugin.getDataFolder(), "spawner_settings.yml");
    }

    public BlockStackSettings getBlockStackSettings(Material material) {
        return this.blockSettings.get(material);
    }

    public BlockStackSettings getBlockStackSettings(Block block) {
        return this.getBlockStackSettings(block.getType());
    }

    public EntityStackSettings getEntityStackSettings(EntityType entityType) {
        return this.entitySettings.get(entityType);
    }

    public EntityStackSettings getEntityStackSettings(LivingEntity entity) {
        return this.getEntityStackSettings(entity.getType());
    }

    public EntityStackSettings getEntityStackSettings(Material material) {
        if (!ItemUtils.isSpawnEgg(material))
            return null;

        for (EntityStackSettings settings : this.entitySettings.values())
            if (settings.getEntityTypeData().spawnEggMaterial() == material)
                return settings;

        return null;
    }

    public ItemStackSettings getItemStackSettings(Material material) {
        return this.itemSettings.get(material);
    }

    public ItemStackSettings getItemStackSettings(Item item) {
        return this.getItemStackSettings(item.getItemStack().getType());
    }

    public SpawnerStackSettings getSpawnerStackSettings(SpawnerType spawnerType) {
        return this.spawnerSettings.get(spawnerType);
    }

    public SpawnerStackSettings getSpawnerStackSettings(EntityType entityType) {
        return this.getSpawnerStackSettings(SpawnerType.of(entityType));
    }

    public SpawnerStackSettings getSpawnerStackSettings(CreatureSpawner creatureSpawner) {
        return this.getSpawnerStackSettings(CompatibilityAdapter.getCreatureSpawnerHandler().getSpawnedType(creatureSpawner));
    }

    public Set<EntityType> getStackableEntityTypes() {
        return this.entitySettings.values().stream()
                .filter(EntityStackSettings::isStackingEnabled)
                .map(EntityStackSettings::getEntityType)
                .collect(Collectors.toSet());
    }

    public Set<EntityType> getStackableEntityTypesWithSpawnEggs() {
        return this.entitySettings.values().stream()
                .filter(x -> x.getEntityTypeData().spawnEggMaterial() != null)
                .filter(EntityStackSettings::isStackingEnabled)
                .map(EntityStackSettings::getEntityType)
                .collect(Collectors.toSet());
    }

    public Set<Material> getStackableItemTypes() {
        return this.itemSettings.values().stream()
                .filter(ItemStackSettings::isStackingEnabled)
                .map(ItemStackSettings::getType)
                .collect(Collectors.toSet());
    }

    public Set<Material> getStackableBlockTypes() {
        return this.blockSettings.values().stream()
                .filter(BlockStackSettings::isStackingEnabled)
                .map(BlockStackSettings::getType)
                .collect(Collectors.toSet());
    }

    public Set<SpawnerType> getStackableSpawnerTypes() {
        return this.spawnerSettings.values().stream()
                .filter(SpawnerStackSettings::isStackingEnabled)
                .map(SpawnerStackSettings::getSpawnerType)
                .collect(Collectors.toSet());
    }

}
