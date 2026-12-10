package dev.rosewood.rosestacker.stack.settings.conditions.spawner;

import dev.rosewood.rosegarden.utils.StringPlaceholders;
import dev.rosewood.rosestacker.manager.LocaleManager;
import dev.rosewood.rosestacker.stack.StackedSpawner;
import java.util.ArrayList;
import java.util.List;
import org.bukkit.block.Block;

public abstract class ConditionTag {

    private final String tag;
    private final boolean perSpawn;

    public ConditionTag(String tag, boolean perSpawn) {
        if (tag == null || tag.trim().isEmpty())
            throw new IllegalArgumentException("Empty or null tag");

        this.tag = tag;
        this.perSpawn = perSpawn;

        String prefix;
        String[] values;
        int index = tag.indexOf(':');
        if (index == -1) {
            prefix = tag;
            values = new String[0];
        } else {
            String[] pieces = tag.split(":", 2);
            prefix = pieces[0];
            values = pieces[1].split(",");
            for (int i = 0; i < values.length; i++)
                values[i] = values[i].trim();
        }

        if (!this.parseValues(values))
            throw new IllegalArgumentException(String.format("Invalid tag arguments for %s", prefix));
    }

    public abstract boolean check(StackedSpawner stackedSpawner, Block spawnBlock);

    public abstract boolean parseValues(String[] values);

    protected abstract List<String> getInfoMessageValues(LocaleManager localeManager);

    public List<String> getInfoMessage(LocaleManager localeManager) {
        List<String> messages = new ArrayList<>();

        String prefix = ConditionTags.getPrefix(this.getClass());
        List<String> values = this.getInfoMessageValues(localeManager);

        String info = localeManager.getLocaleMessage("spawner-condition-" + prefix + "-info");
        if (values.size() == 0) {
            messages.add(localeManager.getLocaleMessage("spawner-condition-info", StringPlaceholders.of("condition", info)));
        } else if (values.size() == 1) {
            StringPlaceholders placeholders = StringPlaceholders.builder("condition", info).add("value", values.get(0)).build();
            messages.add(localeManager.getLocaleMessage("spawner-condition-single", placeholders));
        } else {
            messages.add(localeManager.getLocaleMessage("spawner-condition-list", StringPlaceholders.of("condition", info)));
            for (String value : values) {
                StringPlaceholders placeholders = StringPlaceholders.builder("condition", info).add("message", value).build();
                messages.add(localeManager.getLocaleMessage("spawner-condition-list-item", placeholders));
            }
        }

        return messages;
    }

    public boolean isRequiredPerSpawn() {
        return this.perSpawn;
    }

    @Override
    public String toString() {
        return this.tag;
    }

}
