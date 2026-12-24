package eu.koolfreedom.command.impl;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import eu.koolfreedom.player.AltManager;
import eu.koolfreedom.command.annotation.CommandParameters;
import eu.koolfreedom.command.KoolCommand;
import eu.koolfreedom.util.FUtil;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;

import java.util.List;
import java.util.UUID;

@CommandParameters(name = "alts", description = "Shows other accounts known to be associated with a player or IP", usage = "/alts <player|ip>")
public class AltsCommand extends KoolCommand
{
    private final AltManager altManager = plugin.getAltManager();

    @Override
    public void build(LiteralArgumentBuilder<CommandSourceStack> root)
    {
        root.then(argument("target", StringArgumentType.word())
                .suggests(KoolCommand::suggestOnlinePlayerNames)
                .executes(executes(ctx -> alts(sender(ctx), StringArgumentType.getString(ctx, "target")))));
    }

    private void alts(CommandSender sender, String input)
    {
        String ip;

        if (FUtil.isValidIP(input))
        {
            ip = input;
        }
        else
        {
            OfflinePlayer target = Bukkit.getOfflinePlayerIfCached(input);
            if (target == null || (!target.hasPlayedBefore() && !target.isOnline()))
            {
                msg(sender, playerNotFound);
                return;
            }

            ip = altManager.getLastIP(target.getUniqueId()).orElse(null);
            if (ip == null)
            {
                msg(sender, "<red>No IP history found for <white>" + target.getName());
                return;
            }
        }

        List<OfflinePlayer> matches = FUtil.getOfflinePlayersByIp(ip);
        if (matches.isEmpty())
        {
            msg(sender, "<red>No other accounts found for IP <white>" + ip);
            return;
        }

        msg(sender, "<red>Accounts linked to IP <white>" + ip + "</white>:");

        for (OfflinePlayer p : matches)
        {
            UUID uuid = p.getUniqueId();
            String name = p.getName() != null ? p.getName() : uuid.toString();
            boolean banned = plugin.getBanManager().isBanned(p);
            boolean flagged = plugin.getNoteManager().hasNotes(uuid);

            TextComponent.Builder line = Component.text().append(Component.text("- ", NamedTextColor.GRAY));
            line.append(Component.text(name, NamedTextColor.YELLOW));

            if (banned)
                line.append(Component.text(" [BANNED]", NamedTextColor.RED, TextDecoration.BOLD));
            if (flagged)
                line.append(Component.text(" [FLAGGED]", NamedTextColor.DARK_PURPLE));

            msg(sender, line.build());
        }
    }
}
