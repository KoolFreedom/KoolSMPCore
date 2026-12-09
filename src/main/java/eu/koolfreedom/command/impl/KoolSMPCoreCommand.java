package eu.koolfreedom.command.impl;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import eu.koolfreedom.command.annotation.CommandParameters;
import eu.koolfreedom.command.KoolCommand;
import eu.koolfreedom.config.MainConfig;
import eu.koolfreedom.util.BuildProperties;
import eu.koolfreedom.util.FLog;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;

@CommandParameters(name = "koolsmpcore", description = "Display information about the plugin or reload it.",
        usage = "/<command> [reload]")
public class KoolSMPCoreCommand extends KoolCommand
{
    @Override
    public void build(LiteralArgumentBuilder<CommandSourceStack> root)
    {
        root.executes(executes(ctx ->
                {
                    final String authors = String.join(", ", plugin.getPluginMeta().getAuthors());
                    final String contributors = String.join(", ", plugin.getPluginMeta().getContributors());
                    BuildProperties build = plugin.getBuildMeta();
                    msg(sender(ctx),
                            """
                            <gold>KoolSMPCore <dark_gray>• <gray>The core of the KoolFreedom SMP
                            <gray>Version: <white><version> (<number>)
                            <gray>Author(s): <white><authors>
                            <gray>Contributors: <white><contributors>
                            <gray>Compiled at: <white><date></white> by <white><builder>
                            """,
                            Placeholder.unparsed("version", build.getVersion()),
                            Placeholder.unparsed("number", build.getNumber()),
                            Placeholder.unparsed("authors", authors),
                            Placeholder.unparsed("contributors", contributors),
                            Placeholder.unparsed("date", build.getDate()),
                            Placeholder.unparsed("builder", build.getAuthor()));
                }))
                .then(literal("reload").executes(executes(ctx ->
                {
                    if (!sender(ctx).hasPermission("kfc.senior"))
                    {
                        msg(sender(ctx), noPermission);
                        return;
                    }

                    try
                    {
                        MainConfig.load();
                        plugin.getGroupManager().loadGroups();
                        plugin.getTextFilterListener().loadFilters();
                        plugin.resetAnnouncer();
                        msg(sender(ctx), "<gray>Plugin successfully reloaded");
                    }
                    catch (Exception e)
                    {
                        FLog.error("The plugin failed to reload :(", e);
                    }
                })))
                .then(literal("update").executes(executes(ctx ->
                {
                    if (!sender(ctx).hasPermission("kfc.update"))
                    {
                        msg(sender(ctx), noPermission);
                        return;
                    }

                    try
                    {
                        plugin.getUpdateChecker().checkAndUpdate(sender(ctx));
                    }
                    catch (Exception e)
                    {
                        msg(sender(ctx), "<red>Could not run the update checker! If this error persists after multiple attempts, manually download the new update.");
                        FLog.error("Could not perform update", e);
                    }
                })));
    }
}
