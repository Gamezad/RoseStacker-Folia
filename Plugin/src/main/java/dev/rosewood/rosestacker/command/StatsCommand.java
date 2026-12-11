package dev.rosewood.rosestacker.command;

import dev.rosewood.rosegarden.RosePlugin;
import dev.rosewood.rosegarden.command.framework.BaseRoseCommand;
import dev.rosewood.rosegarden.command.framework.CommandContext;
import dev.rosewood.rosegarden.command.framework.CommandInfo;
import dev.rosewood.rosegarden.command.framework.annotation.RoseExecutable;
import dev.rosewood.rosegarden.utils.StringPlaceholders;
import dev.rosewood.rosestacker.manager.LocaleManager;
import dev.rosewood.rosestacker.manager.StackManager;
import dev.rosewood.rosestacker.stack.Stack;
import dev.rosewood.rosestacker.utils.StackerUtils;
import dev.rosewood.rosestacker.utils.ThreadUtils;

public class StatsCommand extends BaseRoseCommand {

    private final RosePlugin rosePlugin;

    public StatsCommand(RosePlugin rosePlugin) {
        super(rosePlugin);

        this.rosePlugin = rosePlugin;
    }

    @RoseExecutable
    public void execute(CommandContext context) {
        StackManager stackManager = this.rosePlugin.getManager(StackManager.class);
        LocaleManager localeManager = this.rosePlugin.getManager(LocaleManager.class);

        int threadAmount = stackManager.getStackingThreads().size();

        var entityStacks = stackManager.getStackedEntities();
        var itemStacks = stackManager.getStackedItems();
        var blockStacks = stackManager.getStackedBlocks();
        var spawnerStacks = stackManager.getStackedSpawners();

        int entityStackAmount = entityStacks.size();
        int itemStackAmount = itemStacks.size();
        int blockStackAmount = blockStacks.size();
        int spawnerStackAmount = spawnerStacks.size();

        int entityAmount = entityStacks.values().stream().mapToInt(Stack::getStackSize).sum();
        int itemAmount = itemStacks.values().stream().mapToInt(Stack::getStackSize).sum();
        int blockAmount = blockStacks.values().stream().mapToInt(Stack::getStackSize).sum();
        int spawnerAmount = spawnerStacks.values().stream().mapToInt(Stack::getStackSize).sum();

        localeManager.sendCommandMessage(context.getSender(), "command-stats-header");
        localeManager.sendSimpleCommandMessage(context.getSender(), "command-stats-threads", StringPlaceholders.of("amount", StackerUtils.formatNumber(threadAmount)));
        localeManager.sendSimpleCommandMessage(context.getSender(), "command-stats-stacked-entities", StringPlaceholders.of("stackAmount", StackerUtils.formatNumber(entityStackAmount),"total", StackerUtils.formatNumber(entityAmount)));
        localeManager.sendSimpleCommandMessage(context.getSender(), "command-stats-stacked-items", StringPlaceholders.of("stackAmount", StackerUtils.formatNumber(itemStackAmount), "total", StackerUtils.formatNumber(itemAmount)));
        localeManager.sendSimpleCommandMessage(context.getSender(), "command-stats-stacked-blocks", StringPlaceholders.of("stackAmount", StackerUtils.formatNumber(blockStackAmount), "total", StackerUtils.formatNumber(blockAmount)));
        localeManager.sendSimpleCommandMessage(context.getSender(), "command-stats-stacked-spawners", StringPlaceholders.of("stackAmount", StackerUtils.formatNumber(spawnerStackAmount), "total", StackerUtils.formatNumber(spawnerAmount)));
        localeManager.sendSimpleCommandMessage(context.getSender(), "command-stats-active-tasks", StringPlaceholders.of("amount", StackerUtils.formatNumber(ThreadUtils.getActiveThreads())));
    }

    @Override
    protected CommandInfo createCommandInfo() {
        return CommandInfo.builder("stats")
                .descriptionKey("command-stats-description")
                .permission("rosestacker.stats")
                .build();
    }

}
