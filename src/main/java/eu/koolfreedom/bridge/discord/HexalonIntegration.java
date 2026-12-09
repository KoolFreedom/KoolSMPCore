package eu.koolfreedom.bridge.discord;

import discord4j.common.util.Snowflake;
import discord4j.core.GatewayDiscordClient;
import discord4j.core.event.domain.interaction.ButtonInteractionEvent;
import discord4j.core.event.domain.message.MessageCreateEvent;
import discord4j.core.object.component.ActionRow;
import discord4j.core.object.component.Button;
import discord4j.core.object.component.TopLevelMessageComponent;
import discord4j.core.object.entity.Member;
import discord4j.core.object.entity.Message;
import discord4j.core.object.entity.Role;
import discord4j.core.object.entity.User;
import discord4j.core.spec.EmbedCreateSpec;
import discord4j.core.spec.MessageCreateSpec;
import discord4j.core.spec.MessageEditSpec;
import discord4j.rest.util.Color;
import eu.koolfreedom.KoolSMPCore;
import eu.koolfreedom.bridge.DiscordIntegration;
import eu.koolfreedom.bridge.GroupManagement;
import eu.koolfreedom.config.ConfigEntry;
import eu.koolfreedom.event.*;
import eu.koolfreedom.reporting.Report;
import eu.koolfreedom.util.FLog;
import eu.koolfreedom.util.FUtil;
import me.gamingto12.api.HexalonApi;
import me.gamingto12.api.event.DiscordReadyEvent;
import me.gamingto12.api.event.Subscribe;
import net.kyori.adventure.key.Namespaced;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.JoinConfiguration;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.tag.resolver.Formatter;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.command.RemoteConsoleCommandSender;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import reactor.core.publisher.Mono;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/** Hexalon Integration
 * <p>
 *     Hooks into the Hexalon API provided by {@link me.gamingto12.api.HexalonApi} and {@link me.gamingto12.api.HexalonApiProvider}
 * </p>
 *
 * To link separate channels to this integration, go into your Hexalon {@code config.yml} file under the {@code discord.channels} section
 *    and provide it with these values:
 * <p>
 *    broadcasts: "id" # Required if you want everything that calls FUtil.broadcast() or staffAction() to be sent to Discord
 *    adminchat: "id" # Required for AdminChat
 *    reports: "id" # Required for reports
 */
@SuppressWarnings("unused")
public class HexalonIntegration implements DiscordIntegration<HexalonApi>
{
    /** Maps a Discord user ID to the linked Minecraft account, or {@code null} if there is none. */
    @FunctionalInterface
    public interface LinkLookup
    {
        UUID uuid(String discordId);
    }

    private final HexalonApi api;
    private final LinkLookup links;
    private final Namespaced key;
    private final AtomicReference<GatewayDiscordClient> attachedClient = new AtomicReference<>();

    public HexalonIntegration()
    {
        this(discordId -> HexalonApi.get().links().uuid(Snowflake.of(discordId)).orElse(null));
    }

    public HexalonIntegration(LinkLookup links)
    {
        this.api = HexalonApi.get();
        this.links = links;
        // Tags admin chat that we forward from Discord so onAdminChat() does not send it straight back.
        this.key = new NamespacedKey(KoolSMPCore.getInstance(), "hexalon");
    }

    @Override
    public HexalonApi getDiscord()
    {
        return api;
    }

    @Override
    public DiscordIntegration<HexalonApi> register()
    {
        Bukkit.getPluginManager().registerEvents(this, KoolSMPCore.getInstance());
        api.events().subscribe(KoolSMPCore.getInstance(), this);
        api.client().ifPresent(this::attach); // Hexalon may already be connected
        return this;
    }

    @Override
    public boolean channelExists(String name)
    {
        return api.channels().id(name).isPresent();
    }

    // -- HEXALON EVENTS -- //

    @Subscribe
    public void onDiscordReady(DiscordReadyEvent event)
    {
        attach(event.getClient());
    }

    /** Attaches our Discord4J handlers once per client (a reload with a new token creates a new client). */
    private void attach(GatewayDiscordClient client)
    {
        if (attachedClient.getAndSet(client) == client)
            return;

        client.on(MessageCreateEvent.class, this::onDiscordMessage).subscribe();
        client.on(ButtonInteractionEvent.class, this::onButton).subscribe();
    }

    // -- DISCORD EVENTS -- //

    private Mono<Void> onDiscordMessage(MessageCreateEvent event)
    {
        final Message message = event.getMessage();
        final Optional<Snowflake> adminChat = api.channels().id("adminchat");

        // Not our channel, or sent by a webhook (which includes Hexalon's own posts) or a bot: ignore it. Ignoring
        //  webhooks is what stops admin chat from echoing back and forth.
        if (adminChat.isEmpty() || !adminChat.get().equals(message.getChannelId())
                || message.getWebhookId().isPresent()
                || message.getAuthor().map(User::isBot).orElse(true)
                || event.getMember().isEmpty())
        {
            return Mono.empty();
        }

        final Member member = event.getMember().get();

        return member.getRoles().collectList().flatMap(roles ->
                        replyComponent(message).map(reply -> forwardToAdminChat(message, member, roles, reply)))
                .onErrorResume(error ->
                {
                    FLog.error("Could not relay a Discord admin chat message", error);
                    return Mono.empty();
                })
                .then();
    }

    private Mono<Component> replyComponent(Message message)
    {
        return message.getReferencedMessage().map(replied ->
                        replied.getAuthorAsMember()
                                .flatMap(author -> author.getRoles().collectList().map(Optional::of))
                                .defaultIfEmpty(Optional.empty())
                                .onErrorReturn(Optional.empty())
                                .map(roles -> buildReply(replied, roles.orElse(List.of()))))
                .orElseGet(() -> Mono.just(Component.empty()));
    }

    private Component buildReply(Message replied, List<Role> authorRoles)
    {
        final Optional<User> author = replied.getAuthor();
        final String username = author.map(User::getUsername).orElse("Unknown");
        final String name = author.map(user -> user.getGlobalName().orElse(user.getUsername())).orElse("Unknown");
        final Instant created = replied.getTimestamp();
        final Optional<Instant> edited = replied.getEditedTimestamp();

        return FUtil.miniMessage(ConfigEntry.DISCORD_REPLYING_TO_FORMAT.getString(),
                Placeholder.parsed("message_id", replied.getId().asString()),
                Placeholder.parsed("user_id", author.map(user -> user.getId().asString()).orElse("0")),
                Placeholder.parsed("username", username),
                Placeholder.parsed("name", name),
                Placeholder.unparsed("nickname", name),
                roleColorResolver(authorRoles),
                Formatter.booleanChoice("if_has_attachments", !replied.getAttachments().isEmpty()),
                Placeholder.component("attachments", Component.join(JoinConfiguration.newlines(),
                        replied.getAttachments().stream().map(attachment -> Component.text(attachment.getUrl())).toList())),
                Placeholder.component("message", Component.text(replied.getContent())),
                Formatter.date("date_created", toLocal(created)),
                Formatter.booleanChoice("if_edited", edited.isPresent()),
                edited.map(instant -> Formatter.date("date_edited", toLocal(instant))).orElseGet(() -> Placeholder.component("date_edited", Component.empty())),
                Placeholder.component("roles", rolesComponent(authorRoles)));
    }

    private Component forwardToAdminChat(Message message, Member member, List<Role> roles, Component reply)
    {
        final GroupManagement.Group fallback = KoolSMPCore.getInstance().getGroupManager().getGroupByNameOr("discord", discordGroup);
        final Optional<Role> topRole = roles.stream().max(Comparator.comparingInt(Role::getRawPosition));

        final GroupManagement.Group userGroup = switch (ConfigEntry.DISCORD_GROUP_MODE_SWITCH.getInteger())
        {
            case 1 -> topRole.map(role -> KoolSMPCore.getInstance().getGroupManager()
                    .getGroupByNameOr(role.getName(), getGroupFromRole(role))).orElse(fallback);
            case 2 -> topRole.map(this::getGroupFromRole).orElse(fallback);
            default -> fallback;
        };

        final String username = member.getUsername();
        final Component displayName = FUtil.miniMessage(ConfigEntry.DISCORD_USER_FORMAT.getString(),
                Placeholder.parsed("id", member.getId().asString()),
                Placeholder.parsed("username", username),
                Placeholder.parsed("name", member.getGlobalName().orElse(username)),
                Placeholder.unparsed("nickname", member.getDisplayName()),
                roleColorResolver(roles),
                Placeholder.component("roles", rolesComponent(roles)),
                Placeholder.component("reply", reply));

        // Separate lines for attachments, as DiscordSRV did
        message.getAttachments().forEach(attachment ->
                FUtil.asyncAdminChat(displayName, username, userGroup,
                        Component.text(attachment.getUrl()).clickEvent(ClickEvent.openUrl(attachment.getUrl())), key));

        if (!message.getContent().isBlank())
            FUtil.asyncAdminChat(displayName, username, userGroup, Component.text(message.getContent()), key);

        return displayName;
    }

    private Mono<Void> onButton(ButtonInteractionEvent event)
    {
        final Optional<Snowflake> reports = api.channels().id("reports");
        if (reports.isEmpty() || !reports.get().equals(event.getInteraction().getChannelId())
                || event.getInteraction().getMember().isEmpty())
        {
            return Mono.empty();
        }

        final Member member = event.getInteraction().getMember().get();
        final Optional<Message> source = event.getMessage();
        final GatewayDiscordClient client = event.getClient();
        if (source.isEmpty() || !source.get().getAuthor().map(user -> user.getId().equals(client.getSelfId())).orElse(false))
            return Mono.empty();

        final Message message = source.get();
        final String messageId = message.getId().asString();
        final Component userDisplay = Component.text("<@" + member.getId().asString() + ">");
        final String name = member.getUsername();
        final String id = member.getId().asString();
        final Optional<Report> optionalReport = KoolSMPCore.getInstance().getReportManager().getReports(true).stream()
                .filter(report -> report.getAdditionalData().getString("discordMessageId", "-1").equalsIgnoreCase(messageId))
                .findAny();

        return switch (event.getCustomId().toLowerCase())
        {
            case "handled" -> requirePermission(event, member, "kfc.reports.handle", () ->
                    optionalReport.map(report ->
                    {
                        if (report.isResolved())
                            return ephemeral(event, "This report has already been resolved.");
                        report.updateAsync(userDisplay, name, id, Report.ReportStatus.RESOLVED, "Handled");
                        return ephemeral(event, "Report " + report.getId() + " has been marked as handled.");
                    }).orElseGet(() -> message.edit(MessageEditSpec.builder()
                                    .contentOrNull("Unlinked report resolved by <@" + id + ">").build())
                            .then(ephemeral(event, "That report is no longer linked; marked as resolved."))));

            case "invalid" -> requirePermission(event, member, "kfc.reports.close", () ->
                    optionalReport.map(report ->
                    {
                        if (report.isResolved())
                            return ephemeral(event, "This report has already been resolved.");
                        report.updateAsync(userDisplay, name, id, Report.ReportStatus.CLOSED, "Invalid");
                        return ephemeral(event, "Report " + report.getId() + " has been closed.");
                    }).orElseGet(() -> message.delete().then(ephemeral(event,
                            "This report didn't have a message ID associated to it, so we deleted it."))));

            case "purge" -> requirePermission(event, member, "kfc.reports.purge", () ->
                    optionalReport.map(report ->
                    {
                        KoolSMPCore.getInstance().getReportManager().deleteReportsByUuidAsync(userDisplay, name, id, report.getReporter());
                        return ephemeral(event, "Reports are now being deleted as we speak.");
                    }).orElseGet(() -> message.delete().then(ephemeral(event,
                            "This report didn't have a message ID associated to it, so we couldn't delete every report this user filed."))));

            case "reopen" -> requirePermission(event, member, "kfc.reports.reopen", () ->
                    optionalReport.map(report ->
                    {
                        if (!report.isResolved())
                            return ephemeral(event, "This report is already open.");
                        report.updateAsync(userDisplay, name, id, Report.ReportStatus.REOPENED, "Reopened for further investigation");
                        return ephemeral(event, "Report " + report.getId() + " has been re-opened.");
                    }).orElseGet(() -> ephemeral(event, "This report doesn't have a message ID associated to it, so we can't re-open it.")));

            default -> Mono.empty();
        };
    }

    private Mono<Void> requirePermission(ButtonInteractionEvent event, Member member, String permission,
                                         Supplier<Mono<Void>> action)
    {
        if (lacksPermission(member.getId().asString(), permission))
            return ephemeral(event, "You don't have permission to do that.");
        return action.get();
    }

    private static Mono<Void> ephemeral(ButtonInteractionEvent event, String text)
    {
        return event.reply(text).withEphemeral(true);
    }

    // -- BUKKIT EVENTS -- //

    @EventHandler
    public void onReport(PlayerReportEvent event)
    {
        if (!channelExists("reports"))
            return;

        sendReportMessage(event.getReport()).subscribe();
    }

    @EventHandler
    public void onReportUpdated(PlayerReportUpdateEvent event)
    {
        if (!channelExists("reports"))
            return;

        final Report report = event.getReport();
        final String text = "Report updated by " + FUtil.plainText(event.getStaffDisplayName());
        final String storedId = report.getAdditionalData().getString("discordMessageId");

        final Mono<Void> send = storedId == null
                ? sendReportMessage(report)
                : api.channels().get("reports")
                .flatMap(channel -> channel.getMessageById(Snowflake.of(storedId)))
                .flatMap(message -> message.edit(MessageEditSpec.builder()
                        .contentOrNull(text)
                        .embedsOrNull(List.of(createEmbedFromReport(report)))
                        .componentsOrNull(createButtonsFromReport(report))
                        .build()).then())
                .onErrorResume(error -> sendReportMessage(report)); // the old message was deleted

        send.onErrorResume(error ->
        {
            FLog.error("Could not update the Discord report message", error);
            return Mono.empty();
        }).subscribe();
    }

    @EventHandler
    public void onReportDeleted(PlayerReportDeleteEvent event)
    {
        if (!channelExists("reports"))
            return;

        final List<Snowflake> ids = event.getReports().stream()
                .filter(report -> report.getAdditionalData().isString("discordMessageId"))
                .map(report -> Snowflake.of(Objects.requireNonNull(report.getAdditionalData().getString("discordMessageId"))))
                .toList();

        api.channels().get("reports")
                .flatMapMany(channel -> reactor.core.publisher.Flux.fromIterable(ids)
                        .flatMap(id -> channel.getMessageById(id).flatMap(Message::delete).onErrorResume(error -> Mono.empty())))
                .subscribe();
    }

    @EventHandler
    public void onBroadcast(PublicBroadcastEvent event)
    {
        if (!channelExists("broadcasts"))
            return;

        Component message = event.getMessage();
        String text = FUtil.plainText(message);

        // Broadcasts that have no decoration of their own are shown in bold, as before
        if (message.decorations().values().stream().allMatch(state -> state != TextDecoration.State.TRUE))
            text = "**" + text + "**";

        api.channels().send("broadcasts", text).subscribe(ignored -> {},
                error -> FLog.error("Could not send a broadcast to Discord", error));
    }

    @EventHandler
    public void onAdminChat(AdminChatEvent event)
    {
        // Don't echo what we forwarded from Discord, and do nothing without a dedicated channel (staff only!)
        if (event.getSource().equals(key) || !channelExists("adminchat"))
            return;

        final CommandSender sender = event.getCommandSender();
        final String senderName = event.getSenderName() != null ? event.getSenderName() : Objects.requireNonNull(sender).getName();
        final String message = FUtil.plainText(event.getMessage());

        if (sender instanceof Player player && api.webhooks().isEnabled())
        {
            api.webhooks().sendAsPlayer("adminchat", player, message).exceptionally(error ->
            {
                api.channels().send("adminchat", "**" + escape(player.getName()) + "** » " + message).subscribe();
                return null;
            });
            return;
        }

        final String displayName = getSenderDisplayName(sender, event.getSenderDisplay(), senderName);
        api.channels().send("adminchat", "**" + escape(displayName) + "** » " + message).subscribe();
    }

    // -- UTILITY METHODS -- //

    private Mono<Void> sendReportMessage(Report report)
    {
        return api.channels().get("reports")
                .flatMap(channel -> channel.createMessage(MessageCreateSpec.builder()
                        .addEmbed(createEmbedFromReport(report))
                        .addAllComponents(createButtonsFromReport(report))
                        .build()))
                .doOnNext(message ->
                {
                    report.getAdditionalData().set("discordMessageId", message.getId().asString());
                    KoolSMPCore.getInstance().getPlayerRegistry().saveReport(report);
                })
                .then();
    }

    private EmbedCreateSpec createEmbedFromReport(Report report)
    {
        final OfflinePlayer reporter = Bukkit.getOfflinePlayer(report.getReporter());
        final OfflinePlayer reported = Bukkit.getOfflinePlayer(report.getReported());

        final EmbedCreateSpec.Builder embed = EmbedCreateSpec.builder()
                .title((report.getStatus() != Report.ReportStatus.UNRESOLVED ? "**" + report.getStatus().name() + "**: " : "")
                        + "Report for " + reported.getName() + (!reported.isOnline() ? " (offline)" : ""))
                .color(Color.of(report.getStatus().getAwtColor().getRGB() & 0xFFFFFF))
                .description(report.getReason())
                .footer("ID " + report.getId() + " • Reported by " + reporter.getName(),
                        "https://minotar.net/helm/" + reporter.getName() + ".png")
                .timestamp(Instant.ofEpochSecond(report.getTimestamp()));

        if (report.getLastNote() != null)
            embed.addField("Staff Note", report.getLastNote(), true);

        return embed.build();
    }

    private List<TopLevelMessageComponent> createButtonsFromReport(Report report)
    {
        return List.of(report.isResolved()
                ? ActionRow.of(Button.primary("reopen", "Re-open"))
                : ActionRow.of(Button.primary("handled", "Resolve"),
                Button.primary("invalid", "Invalid"),
                Button.danger("purge", "Purge")));
    }

    private boolean lacksPermission(String discordId, String permission)
    {
        final UUID uuid = links.uuid(discordId);
        if (uuid == null)
            return true;

        final OfflinePlayer player = Bukkit.getOfflinePlayer(uuid);
        if (!player.isOnline() && !player.hasPlayedBefore())
            return true;

        // Online: ask Bukkit, which understands group children and op defaults (this is what /reports uses).
        final Player online = player.getPlayer();
        if (online != null)
            return !online.hasPermission(permission);

        // Offline: only what the permissions plugin has stored can be seen.
        return !KoolSMPCore.getInstance().getGroupManager().getVaultPermissions().playerHas(null, player, permission);
    }

    private GroupManagement.Group getGroupFromRole(Role role)
    {
        final String roleId = role.getId().asString();
        final int color = role.getPrimaryColor().getRGB() & 0xFFFFFF;

        if (!roleMap.containsKey(roleId) || roleMap.get(roleId).getColor().value() != color
                || !roleMap.get(roleId).getName().equalsIgnoreCase(role.getName()))
        {
            roleMap.remove(roleId);
            roleMap.put(roleId, GroupManagement.Group.createGroup(roleId, role.getName(),
                    Component.text(role.getName()).color(TextColor.color(color)), TextColor.color(color)));
        }

        return roleMap.get(roleId);
    }

    /** The color of the highest role that has one, like Discord shows a member's name. */
    private static TagResolver roleColorResolver(List<Role> roles)
    {
        final Optional<Role> coloured = roles.stream()
                .filter(role -> (role.getPrimaryColor().getRGB() & 0xFFFFFF) != 0)
                .max(Comparator.comparingInt(Role::getRawPosition));

        return coloured.<TagResolver>map(role ->
                        Placeholder.styling("role_color", builder -> builder.color(TextColor.color(role.getPrimaryColor().getRGB() & 0xFFFFFF))))
                .orElseGet(() -> Placeholder.styling("role_color", builder -> builder.color(NamedTextColor.WHITE)));
    }

    private static Component rolesComponent(List<Role> roles)
    {
        if (roles.isEmpty())
            return Component.text("(none)").color(NamedTextColor.GRAY);

        final Component dash = Component.text(" - ").color(NamedTextColor.GRAY);
        return dash.append(Component.join(JoinConfiguration.separator(Component.newline().append(dash)),
                roles.stream()
                        .sorted(Comparator.comparingInt(Role::getRawPosition).reversed())
                        .map(role -> Component.text(role.getName()).color(TextColor.color(role.getPrimaryColor().getRGB() & 0xFFFFFF)))
                        .toList()));
    }

    private String getSenderDisplayName(CommandSender sender, Component fallback, String senderName)
    {
        if (sender instanceof ConsoleCommandSender || sender instanceof RemoteConsoleCommandSender)
            return sender.getName();

        if (sender instanceof Mob mob && mob.customName() != null)
            return FUtil.plainText(mob.customName());

        if (fallback != null)
            return FUtil.plainText(fallback);

        return sender != null ? sender.getName() : senderName;
    }

    private static LocalDateTime toLocal(Instant instant)
    {
        return LocalDateTime.ofInstant(instant, ZoneId.systemDefault());
    }

    /** Stops names from formatting Discord messages. */
    private static String escape(String text)
    {
        return text.replaceAll("([\\\\*_~`|>])", "\\\\$1");
    }
}