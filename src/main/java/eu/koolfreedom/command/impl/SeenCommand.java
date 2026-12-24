package eu.koolfreedom.command.impl;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import eu.koolfreedom.command.annotation.CommandParameters;
import eu.koolfreedom.command.KoolCommand;
import eu.koolfreedom.punishment.Punishment;
import eu.koolfreedom.punishment.note.PlayerNote;
import eu.koolfreedom.reporting.Report;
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
    private static final int RECENT_PUNISHMENT_LIMIT = 5;
    private final DateTimeFormatter fmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault());

    @Override
    public void build(LiteralArgumentBuilder<CommandSourceStack> root)
    {
        root.then(argument("target", StringArgumentType.word())
                .suggests(KoolCommand::suggestOnlinePlayerNames)
                .executes(executes(ctx -> seen(sender(ctx), StringArgumentType.getString(ctx, "target")))));
    }

    private void seen(CommandSender sender, String input)
    {
        if (FUtil.isValidIP(input))
        {
            final List<OfflinePlayer> targets = FUtil.getOfflinePlayersByIp(input);
            if (targets.isEmpty())
            {
                msg(sender, "<red>No players found with IP <white>" + input + "</white>.");
                return;
            }
            msg(sender, "<gold>Players with IP <white>" + input + "</white>:");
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
        final UUID uuid = target.getUniqueId();
        final String name = target.getName() != null ? target.getName() : uuid.toString();
        msg(sender, "<red>Player Info: <gold>" + name + "</gold> <gray>(" + uuid + ")</gray>");

        long first = target.getFirstPlayed();
        long last = target.getLastLogin();

        long played = 0;
        try {
            int ticks = target.getStatistic(Statistic.PLAY_ONE_MINUTE);
            played = ticks / 20L; // seconds
        } catch (Exception ignored) {}

        final String firstStr = first > 0 ? fmt.format(Instant.ofEpochMilli(first)) : "Unknown";
        final String lastStr = last > 0 ? fmt.format(Instant.ofEpochMilli(last)) : "Unknown";
        final String playStr = played > 0 ? formatDuration(played) : "Unknown";

        msg(sender, "<gray>First Join: <red><first>",
                Placeholder.unparsed("first", firstStr));
        msg(sender, "<gray>Last Seen: <red><last>",
                Placeholder.unparsed("last", lastStr));
        msg(sender, "<gray>Playtime: <red><playtime>",
                Placeholder.unparsed("playtime", playStr));

        final String ip = forcedIp != null ? forcedIp : plugin.getAltManager().getLastIP(uuid).orElse(null);

        boolean muted = plugin.getMuteManager() != null && plugin.getMuteManager().isMuted(target);
        boolean frozen = target.isOnline() && plugin.getFreezeManager() != null && plugin.getFreezeManager().isFrozen((Player) target);
        boolean banned = plugin.getBanManager().isBanned(target);
        boolean opped = target.isOp();
        boolean white = target.isWhitelisted();

        if (sender.hasPermission("kfc.seen.viewip"))
        {
            if (ip != null)
            {
                final Component ipComp = Component.text(ip).clickEvent(ClickEvent.copyToClipboard(ip))
                        .hoverEvent(Component.text("Click to copy IP"));
                sender.sendMessage(FUtil.miniMessage("<gray>IP:</gray> ").append(ipComp));
            }
            else
            {
                msg(sender, "<gray>IP:</gray> <red>Unknown");
            }
        }
        else
        {
            msg(sender, "<gray>IP:</gray> <red>[Hidden]</red>");
        }

        if (sender.hasPermission("kfc.alts") && ip != null)
        {
            final List<String> alts = FUtil.getOfflinePlayersByIp(ip).stream()
                    .map(OfflinePlayer::getName)
                    .filter(n -> n != null && !n.equalsIgnoreCase(name))
                    .collect(Collectors.toList());
            msg(sender, "<gray>Alts:</gray> <red><alts>",
                    Placeholder.unparsed("alts", alts.isEmpty() ? "None" : String.join(", ", alts)));
        }

        if (sender.hasPermission("kfc.notes.view"))
        {
            final List<PlayerNote> notes = plugin.getNoteManager().getNotes(uuid);
            if (!notes.isEmpty())
            {
                msg(sender, FUtil.miniMessage("<gray>Notes:</gray>"));
                for (PlayerNote n : notes)
                {
                    msg(sender, "<gray>  - [<time>] <author>: <message>",
                            Placeholder.unparsed("time", n.timestamp().toString()),
                            Placeholder.unparsed("author", n.author()),
                            Placeholder.unparsed("message", n.message()));
                }
            }
            else
            {
                msg(sender, "<gray>Notes:</gray> <white>None");
            }
        }

        final String status = (muted ? "Muted" : "Not Muted") + ", " + (frozen ? "Frozen" : "Not Frozen");
        msg(sender, "<gray>Muted/Frozen:</gray> <red>" + status + "</red>");
        msg(sender, "<gray>OP:</gray> <red>" + (opped ? "Yes" : "No") + "</red>");
        msg(sender, "<gray>Banned:</gray> <red>" + (banned ? "Yes" : "No") + "</red>");
        msg(sender, "<gray>Whitelisted:</gray> <red>" + (white ? "Yes" : "No") + "</red>");

        if (sender.hasPermission("kfc.history"))
        {
            final List<Punishment> punishments = plugin.getRecordKeeper()
                    .getPunishmentHistory(uuid.toString(), RECENT_PUNISHMENT_LIMIT).stream().toList();
            msg(sender, "<gray>Recent punishments (up to <limit>): <white><count>",
                    Placeholder.unparsed("limit", String.valueOf(RECENT_PUNISHMENT_LIMIT)),
                    Placeholder.unparsed("count", String.valueOf(punishments.size())));
            punishments.forEach(punishment -> msg(sender,
                    "<dark_gray>• <yellow><type></yellow> <gray>by <white><staff></white> <dark_gray>| <gray><date> <dark_gray>| <gray><reason>",
                    Placeholder.unparsed("type", valueOr(punishment.getType(), "UNKNOWN")),
                    Placeholder.unparsed("staff", valueOr(punishment.getBy(), "Unknown")),
                    Placeholder.unparsed("date", fmt.format(Instant.ofEpochMilli(punishment.getIssued()))),
                    Placeholder.unparsed("reason", valueOr(punishment.getReason(), "No reason provided"))));
        }

        if (sender.hasPermission("kfc.reports"))
        {
            final List<Report> reports = plugin.getReportManager().getReports(true);
            final long received = reports.stream().filter(report -> report.getReported().equals(uuid)).count();
            final long unresolvedReceived = reports.stream()
                    .filter(report -> report.getReported().equals(uuid) && !report.isResolved())
                    .count();
            final long filed = reports.stream().filter(report -> report.getReporter().equals(uuid)).count();
            msg(sender, "<gray>Reports:</gray> <white><received> received (<unresolved> unresolved), <filed> filed",
                    Placeholder.unparsed("received", String.valueOf(received)),
                    Placeholder.unparsed("unresolved", String.valueOf(unresolvedReceived)),
                    Placeholder.unparsed("filed", String.valueOf(filed)));
        }
    }

    private String valueOr(String value, String fallback)
    {
        return value == null || value.isBlank() ? fallback : value;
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
