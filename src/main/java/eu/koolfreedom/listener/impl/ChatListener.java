package eu.koolfreedom.listener.impl;

import eu.koolfreedom.listener.KoolListener;
import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class ChatListener extends KoolListener
{
	public ChatListener() {}

	@EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
	public void allowPinging(AsyncChatEvent event)
	{
		final Player player = event.getPlayer();
		final String message = event.signedMessage().message();

		final List<Player> onlinePlayers = new ArrayList<>(Bukkit.getOnlinePlayers());
		final Map<String, Player> playersByName = new HashMap<>();
		onlinePlayers.forEach(target -> playersByName.put(target.getName().toLowerCase(Locale.ROOT), target));
		final String playerNames = onlinePlayers.stream()
				.map(Player::getName)
				.sorted(Comparator.comparingInt(String::length).reversed())
				.map(Pattern::quote)
				.reduce((left, right) -> left + "|" + right)
				.orElse("(?!)");
		final Pattern mentionPattern = Pattern.compile(
				"(?iu)(?<![\\p{L}\\p{N}_])(?:@(?<special>everyone|here)|@?(?<name>" + playerNames + "))(?![\\p{L}\\p{N}_])");
		final Matcher matcher = mentionPattern.matcher(message);
		final var highlightedMessage = Component.text();
		final Set<UUID> pingedPlayerIds = new LinkedHashSet<>();
		final boolean canPingEveryone = player.hasPermission("kfc.ping_everyone");
		int lastEnd = 0;
		boolean hasPing = false;

		while (matcher.find())
		{
			final String special = matcher.group("special");
			final Player target = special == null
					? playersByName.get(matcher.group("name").toLowerCase(Locale.ROOT))
					: null;
			if (special != null && !canPingEveryone)
				continue;
			if (special == null && target == null)
				continue;

			highlightedMessage.append(Component.text(message.substring(lastEnd, matcher.start()), NamedTextColor.YELLOW));
			final String renderedMention = special == null ? "@" + target.getName() : matcher.group();
			highlightedMessage.append(Component.text(renderedMention, NamedTextColor.GOLD));
			lastEnd = matcher.end();
			hasPing = true;

			if (special != null)
				onlinePlayers.stream().map(Player::getUniqueId).forEach(pingedPlayerIds::add);
			else
				pingedPlayerIds.add(target.getUniqueId());
		}

		if (hasPing)
		{
			highlightedMessage.append(Component.text(message.substring(lastEnd), NamedTextColor.YELLOW));
			final Component pingMessage = highlightedMessage.build();
			final Component plainMessage = Component.text(message, NamedTextColor.WHITE);
			final Set<UUID> highlightedPlayerIds = new HashSet<>(pingedPlayerIds);
			highlightedPlayerIds.remove(player.getUniqueId());
			final Set<Audience> viewers = new HashSet<>(event.viewers());
			final Component chatPrefix = player.displayName()
					.append(Component.text(" -> ", NamedTextColor.DARK_GRAY));
			event.setCancelled(true);
			Bukkit.getScheduler().runTask(plugin, () ->
			{
				for (Audience viewer : viewers)
				{
					final Component renderedMessage = viewer instanceof Player recipient
							&& highlightedPlayerIds.contains(recipient.getUniqueId())
							? pingMessage
							: plainMessage;
					viewer.sendMessage(chatPrefix.append(renderedMessage));
				}
				pingedPlayerIds.stream()
						.map(Bukkit::getPlayer)
						.filter(Objects::nonNull)
						.filter(Player::isOnline)
						.forEach(target -> target.playSound(target.getLocation(), Sound.BLOCK_NOTE_BLOCK_PLING, 1.0F, 1.0F));
			});
		}
	}
}
