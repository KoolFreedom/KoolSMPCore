package eu.koolfreedom.command.impl;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import eu.koolfreedom.command.annotation.CommandParameters;
import eu.koolfreedom.command.KoolCommand;
import eu.koolfreedom.punishment.note.PlayerNote;
import eu.koolfreedom.util.FUtil;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.Statistic;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

@CommandParameters(name = "seen", description = "Shows information about a player or IP", usage = "/seen <player|ip>")
public class SeenCommand extends KoolCommand
{
    private final DateTimeFormatter fmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault());

    @Override
    public void build(LiteralArgumentBuilder<CommandSourceStack> root)
    {
        root.then(argument("target", StringArgumentType.word())
                .executes(executes(ctx -> seen(sender(ctx), StringArgumentType.getString(ctx, "target")))));
    }

    private void seen(CommandSender sender, String input)
    {
        if (FUtil.isValidIP(input))
        {
            List<OfflinePlayer> targets = FUtil.getOfflinePlayersByIp(input);
            if (targets.isEmpty())
            {
                msg(sender, "<red>No players found with IP <white>" + input + "</white>.");
                return;
            }
            msg(sender, FUtil.miniMessage("<gold>Players with IP <white>" + input + "</white>:"));
            targets.forEach(p -> displayPlayer(sender, p, input));
            return;
        }

        OfflinePlayer target = Bukkit.getOfflinePlayerIfCached(input);
        if (target == null || (!target.hasPlayedBefore() && !target.isOnline()))
        {
            target = Bukkit.getPlayerExact(input);
            if (target == null)
            {
                msg(sender, playerNotFound);
                return;
            }
        }
        displayPlayer(sender, target, null);
    }

    private void displayPlayer(CommandSender sender, OfflinePlayer target, String forcedIp)
    {
        UUID uuid = target.getUniqueId();
        String name = target.getName() != null ? target.getName() : uuid.toString();
        msg(sender, FUtil.miniMessage("<red>Player Info: <gold>" + name + "</gold> <gray>(" + uuid + ")</gray>"));

        long first = target.getFirstPlayed();
        long last = target.getLastLogin();

        long played = 0;
        try {
            int ticks = target.getStatistic(Statistic.PLAY_ONE_MINUTE);
            played = ticks / 20L; // seconds
        } catch (Exception ignored) {}

        String firstStr = first > 0 ? fmt.format(Instant.ofEpochMilli(first)) : "Unknown";
        String lastStr = last > 0 ? fmt.format(Instant.ofEpochMilli(last)) : "Unknown";
        String playStr = played > 0 ? formatDuration(played) : "Unknown";

        msg(sender, "<gray>First Join: <red><first>",
                Placeholder.unparsed("first", firstStr));
        msg(sender, "<gray>Last Seen: <red><last>",
                Placeholder.unparsed("last", lastStr));
        msg(sender, "<gray>Playtime: <red><playtime>",
                Placeholder.unparsed("playtime", playStr));

        String ip = forcedIp != null ? forcedIp : plugin.getAltManager().getLastIP(uuid).orElse("Cannot find IP");
        List<String> alts = FUtil.getOfflinePlayersByIp(ip).stream()
                .map(OfflinePlayer::getName)
                .filter(n -> n != null && !n.equalsIgnoreCase(name))
                .collect(Collectors.toList());

        List<PlayerNote> notes = plugin.getNoteManager().getNotes(uuid);

        boolean muted = plugin.getMuteManager() != null && plugin.getMuteManager().isMuted(target);
        boolean frozen = target.isOnline() && plugin.getFreezeManager() != null && plugin.getFreezeManager().isFrozen((Player) target);
        boolean banned = plugin.getBanManager().isBanned(target);
        boolean opped = target.isOp();
        boolean white = target.isWhitelisted();

        if (sender.hasPermission("kfc.seen.viewip"))
        {
            Component ipComp = Component.text(ip).clickEvent(ClickEvent.copyToClipboard(ip))
                    .hoverEvent(Component.text("Click to copy IP"));
            sender.sendMessage(FUtil.miniMessage("<gray>IP:</gray> ").append(ipComp));
        }
        else
        {
            msg(sender, FUtil.miniMessage("<gray>IP:</gray> <red>[Hidden]</red>"));
        }

        if (!alts.isEmpty())
        {
            msg(sender, FUtil.miniMessage("<gray>Alts:</gray> <red>" + String.join(", ", alts)));
        }

        if (!notes.isEmpty())
        {
            msg(sender, FUtil.miniMessage("<gray>Notes:</gray>"));
            for (PlayerNote n : notes)
            {
                msg(sender, FUtil.miniMessage("  <red>- [" + n.timestamp() + "] " + n.author() + ": " + n.message() + "</red>"));
            }
        }
        else
        {
            msg(sender, FUtil.miniMessage("<gray>Notes:</gray> <red>None"));
        }

        String status = (muted ? "Muted" : "Not Muted") + ", " + (frozen ? "Frozen" : "Not Frozen");
        msg(sender, FUtil.miniMessage("<gray>Muted/Frozen:</gray> <red>" + status + "</red>"));
        msg(sender, FUtil.miniMessage("<gray>OP:</gray> <red>" + (opped ? "Yes" : "No") + "</red>"));
        msg(sender, FUtil.miniMessage("<gray>Banned:</gray> <red>" + (banned ? "Yes" : "No") + "</red>"));
        msg(sender, FUtil.miniMessage("<gray>Whitelisted:</gray> <red>" + (white ? "Yes" : "No") + "</red>"));
    }

    private String formatDuration(long totalSeconds)
    {
        if (totalSeconds <= 0) return "0s";
        long days = totalSeconds / 86400;
        long hours = (totalSeconds % 86400) / 3600;
        long minutes = (totalSeconds % 3600) / 60;
        long secs = totalSeconds % 60;
        StringBuilder sb = new StringBuilder();
        if (days > 0) sb.append(days).append("d ");
        if (hours > 0) sb.append(hours).append("h ");
        if (minutes > 0) sb.append(minutes).append("m ");
        if (secs > 0) sb.append(secs).append("s");
        return sb.toString().trim();
    }
}
