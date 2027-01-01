/*
 * DiscordSRV - https://github.com/DiscordSRV/DiscordSRV
 *
 * Copyright (C) 2016 - 2024 Austin "Scarsz" Shapiro
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as
 * published by the Free Software Foundation, either version 3 of the
 * License, or (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public
 * License along with this program.  If not, see
 * <http://www.gnu.org/licenses/gpl-3.0.html>.
 */

package github.scarsz.discordsrv.listeners;

import com.vdurmont.emoji.EmojiParser;
import github.scarsz.discordsrv.Debug;
import github.scarsz.discordsrv.DiscordSRV;
import github.scarsz.discordsrv.api.events.*;
import github.scarsz.discordsrv.hooks.DynmapHook;
import github.scarsz.discordsrv.hooks.VaultHook;
import github.scarsz.discordsrv.objects.proxy.CommandSenderDynamicProxy;
import github.scarsz.discordsrv.util.*;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.MessageSticker;
import net.dv8tion.jda.api.entities.Role;
import net.dv8tion.jda.api.events.message.guild.GuildMessageReceivedEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextReplacementConfig;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.Tag;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.apache.commons.io.FileUtils;
import org.apache.commons.lang3.StringUtils;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.regex.Pattern;

public class DiscordChatListener extends ListenerAdapter {

    @Override
    public void onGuildMessageReceived(GuildMessageReceivedEvent event) {
        // if message is from null author or self do not process
        if ((event.getMember() == null && !event.isWebhookMessage()) || DiscordUtil.getJda() == null || event.getAuthor().equals(DiscordUtil.getJda().getSelfUser()))
            return;

        // block webhooks
        if (event.isWebhookMessage()) {
            // Prevent our own webhook from being picked up
            String webhook = WebhookUtil.getWebhookUrlFromCache(event.getChannel());
            if (webhook != null && webhook.split("/")[6].equals(event.getAuthor().getId())) return;

            if (DiscordSRV.config().getBoolean("DiscordChatChannelBlockWebhooks")) {
                DiscordSRV.debug(Debug.DISCORD_TO_MINECRAFT, "Received Discord message from webhook " + event.getAuthor() + " but DiscordChatChannelBlockWebhooks is on");
                return;
            }
        }

        // canned responses
        for (Map.Entry<String, String> entry : DiscordSRV.getPlugin().getCannedResponses().entrySet()) {
            if (event.getMessage().getContentRaw().toLowerCase().startsWith(entry.getKey().toLowerCase())) {
                String discordMessage = entry.getValue();
                discordMessage = PlaceholderUtil.replacePlaceholdersToDiscord(discordMessage);

                DiscordUtil.sendMessage(event.getChannel(), MessageUtil.strip(discordMessage));
                return; // found a canned response, return so the message doesn't get processed further
            }
        }

        DiscordSRV.api.callEvent(new DiscordGuildMessageReceivedEvent(event));

        // don't proceed if this channel is not defined in the config, or if it's the "link" channel (reserved for account linking)
        String destinationChannel = DiscordSRV.getPlugin().getDestinationGameChannelNameForTextChannel(event.getChannel());
        if (destinationChannel == null || "link".equalsIgnoreCase(destinationChannel)) return;

        // sanity & intention checks
        String message = event.getMessage().getContentRaw();
        if (StringUtils.isBlank(message) && event.getMessage().getAttachments().isEmpty() && event.getMessage().getStickers().isEmpty()) return;
        if (processPlayerListCommand(event, message)) return;
        if (processConsoleCommand(event, event.getMessage().getContentRaw())) return;

        // sanitise
        message = message.replace("\u001B", "");

        // return if should not send discord chat
        if (!DiscordSRV.config().getBoolean("DiscordChatChannelDiscordToMinecraft")) return;

        // enforce required account linking
        if (DiscordSRV.config().getBoolean("DiscordChatChannelRequireLinkedAccount") && !event.getAuthor().isBot()) {
            if (DiscordSRV.getPlugin().getAccountLinkManager() == null) {
                event.getAuthor().openPrivateChannel().queue(privateChannel -> privateChannel.sendMessage(LangUtil.Message.FAILED_TO_CHECK_LINKED_ACCOUNT.toString()).queue());
                DiscordUtil.deleteMessage(event.getMessage());
                return;
            }

            boolean hasLinkedAccount = DiscordSRV.getPlugin().getAccountLinkManager().getUuid(event.getAuthor().getId()) != null;
            if (!hasLinkedAccount) {
                LangUtil.Message formatOption = LangUtil.Message.LINKED_ACCOUNT_REQUIRED;
                String format = formatOption.toString();
                if (format != null && !format.isEmpty()) {
                    String msg = event.getMessage().getContentRaw();
                    String placeholder = "%message%";
                    String strippedSuffix = "...";

                    int maxLength = Message.MAX_CONTENT_LENGTH;
                    int messagelessLength = format.replace(placeholder, "").length();

                    String output;
                    if (messagelessLength + msg.length() > maxLength) {
                        int adjustedLength = maxLength - messagelessLength;
                        if (adjustedLength <= 0) {
                            DiscordSRV.error(formatOption.getKeyName() + " cannot fit " + placeholder + " within " + maxLength + " characters");
                            output = format.substring(0, maxLength);
                        } else {
                            int suffixLength = strippedSuffix.length();
                            if (adjustedLength > suffixLength) {
                                adjustedLength -= suffixLength;
                                msg = msg.substring(0, adjustedLength) + strippedSuffix;
                            }
                            output = format.replace(placeholder, msg);
                        }
                    } else {
                        output = format.replace(placeholder, msg);
                    }
                    event.getAuthor().openPrivateChannel().queue(privateChannel ->
                            privateChannel.sendMessage(output).queue());
                }

                DiscordUtil.deleteMessage(event.getMessage());
                return;
            }
        }

        // block bots
        if (DiscordSRV.config().getBoolean("DiscordChatChannelBlockBots") && event.getAuthor().isBot() && !event.isWebhookMessage()) {
            DiscordSRV.debug(Debug.DISCORD_TO_MINECRAFT, "Received Discord message from bot " + event.getAuthor() + " but DiscordChatChannelBlockBots is on");
            return;
        }

        // blocked ids
        if (DiscordSRV.config().getStringList("DiscordChatChannelBlockedIds").contains(event.getAuthor().getId())) {
            DiscordSRV.debug(Debug.DISCORD_TO_MINECRAFT, "Received Discord message from user " + event.getAuthor() + " but they are on the DiscordChatChannelBlockedIds list");
            return;
        }

        // blocked roles
        if (!event.isWebhookMessage()) {
            boolean hasRole = DiscordSRV.config().getStringList("DiscordChatChannelBlockedRolesIds").stream().anyMatch(id -> event.getMember().getRoles().stream().anyMatch(r -> r.getId().equals(id)));
            boolean whitelist = DiscordSRV.config().getBoolean("DiscordChatChannelBlockedRolesAsWhitelist");
            if (whitelist != hasRole) {
                DiscordSRV.debug(Debug.DISCORD_TO_MINECRAFT, "Received Discord message from user " + event.getAuthor() + " but they " + (whitelist ? "don't " : "") + "have a role from the DiscordChatChannelBlockedRolesIds list");
                event.getMessage().addReaction("❌").queue();
                return;
            }
        }

        DiscordGuildMessagePreProcessEvent preEvent = DiscordSRV.api.callEvent(new DiscordGuildMessagePreProcessEvent(event));
        if (preEvent.isCancelled()) {
            DiscordSRV.debug(Debug.DISCORD_TO_MINECRAFT, "DiscordGuildMessagePreProcessEvent was cancelled, message send aborted");
            return;
        }

        List<Role> selectedRoles = !event.isWebhookMessage() ? DiscordSRV.getPlugin().getSelectedRoles(event.getMember()) : Collections.emptyList();
        Role topRole = !selectedRoles.isEmpty() ? selectedRoles.get(0) : null;

        // if there are attachments send them all as one message
        if (!event.getMessage().getAttachments().isEmpty()) {
            for (Message.Attachment attachment : event.getMessage().getAttachments().subList(0, Math.min(event.getMessage().getAttachments().size(), 3))) {
                if (handleMessageAddons(event, preEvent, selectedRoles, topRole, attachment.getUrl())) return;
            }
        }

        // if there are stickers send them all as one message
        if (!event.getMessage().getStickers().isEmpty()) {
            for (MessageSticker sticker : event.getMessage().getStickers().subList(0, Math.min(event.getMessage().getStickers().size(), 3))) {
                if (handleMessageAddons(event, preEvent, selectedRoles, topRole, getStickerUrl(sticker))) return;
            }
        }

        if (StringUtils.isBlank(event.getMessage().getContentRaw())) return;

        // apply regex filters
        for (Map.Entry<Pattern, String> entry : DiscordSRV.getPlugin().getDiscordRegexes().entrySet()) {
            message = entry.getKey().matcher(message).replaceAll(entry.getValue());
            if (StringUtils.isBlank(message)) {
                DiscordSRV.debug(Debug.DISCORD_TO_MINECRAFT, "Not processing Discord message because it was cleared by a filter: " + entry.getKey().pattern());
                return;
            }
        }

        if (message.length() > DiscordSRV.config().getInt("DiscordChatChannelTruncateLength")) {
            event.getMessage().addReaction("\uD83D\uDCAC").queue(v -> event.getMessage().addReaction("❗").queue());
            message = message.substring(0, DiscordSRV.config().getInt("DiscordChatChannelTruncateLength"));
        }

        // strip colors if role doesn't have permission
        List<String> rolesAllowedToColor = DiscordSRV.config().getStringList("DiscordChatChannelRolesAllowedToUseColorCodesInChat");
        boolean shouldStripColors = !rolesAllowedToColor.contains("@everyone");
        if (!event.isWebhookMessage()) {
            for (Role role : event.getMember().getRoles())
                if (rolesAllowedToColor.contains(role.getName()) || rolesAllowedToColor.contains(role.getId()))
                    shouldStripColors = false;
        }
        if (shouldStripColors) message = MessageUtil.stripLegacy(message);

        // get the correct format message
        String destinationGameChannelNameForTextChannel = DiscordSRV.getPlugin().getDestinationGameChannelNameForTextChannel(event.getChannel());
        String formatMessage = MessageFormatResolver.getMessageFormat(selectedRoles, destinationGameChannelNameForTextChannel);

        message = message != null ? message : "<blank message>";
        boolean isLegacy = MessageUtil.isLegacy(message);

        Component reserialized = MessageUtil.reserializeToMinecraftBasedOnConfig(message);
        message = shouldStripColors ? PlainTextComponentSerializer.plainText().serialize(reserialized) : MessageUtil.toPlain(reserialized, isLegacy);
        message = DiscordUtil.convertMentionsToNames(message);

        if (StringUtils.isBlank(message)) {
            // just emotes
            DiscordSRV.debug(Debug.DISCORD_TO_MINECRAFT, "Ignoring message from " + event.getAuthor() + " because it became completely blank after reserialization (emote filtering)");
            return;
        }

        String emojiBehavior = DiscordSRV.config().getString("DiscordChatChannelEmojiBehavior");
        boolean hideEmoji = emojiBehavior.equalsIgnoreCase("hide");
        if (hideEmoji && StringUtils.isBlank(EmojiParser.removeAllEmojis(message))) {
            DiscordSRV.debug(Debug.DISCORD_TO_MINECRAFT, "Ignoring message from " + event.getAuthor() + " because it became completely blank after removing unicode emojis");
            return;
        }

        if (emojiBehavior.equalsIgnoreCase("show")) {
            // emojis already exist as unicode
        } else if (hideEmoji) {
            message = EmojiParser.removeAllEmojis(message);
        } else {
            // parse emojis from unicode back to :code:
            message = EmojiParser.parseToAliases(message);
        }
        String finalMessage = message;

        // never parse formatting from users that aren't allowed to use it
        Component messageComponent = shouldStripColors ? MessageUtil.plainTextToComponent(finalMessage) : MessageUtil.toComponent(finalMessage);
        Component component = applyFormattingAndConvertToComponent(formatMessage, messageComponent, event, selectedRoles, topRole, emojiBehavior, hideEmoji);

        DiscordGuildMessagePostProcessEvent postEvent = DiscordSRV.api.callEvent(new DiscordGuildMessagePostProcessEvent(event, preEvent.isCancelled(), component));
        if (postEvent.isCancelled()) {
            DiscordSRV.debug(Debug.DISCORD_TO_MINECRAFT, "DiscordGuildMessagePostProcessEvent was cancelled, message send aborted");
            return;
        }

        DiscordSRV.getPlugin().getPluginHooks().stream()
                .filter(pluginHook -> pluginHook instanceof DynmapHook)
                .map(pluginHook -> (DynmapHook) pluginHook)
                .findAny().ifPresent(dynmapHook -> {
                    String chatFormat = applyFormattingAndKeepLegacy(LangUtil.Message.DYNMAP_CHAT_FORMAT.toString(), finalMessage, event, selectedRoles, emojiBehavior, hideEmoji);
                    String nameFormat = applyFormattingAndKeepLegacy(LangUtil.Message.DYNMAP_NAME_FORMAT.toString(), finalMessage, event, selectedRoles, emojiBehavior, hideEmoji);

                    nameFormat = MessageUtil.strip(nameFormat);
                    dynmapHook.broadcastMessageToDynmap(nameFormat, chatFormat);
        });

        DiscordSRV.getPlugin().broadcastMessageToMinecraftServer(
                DiscordSRV.getPlugin().getDestinationGameChannelNameForTextChannel(event.getChannel()),
                postEvent.getMinecraftMessage(),
                event.getAuthor()
        );
    }

    static String getStickerUrl(MessageSticker sticker) {
        switch (sticker.getFormatType()) {
            case UNKNOWN: // JDA doesn't know about GIF stickers, which aren't available from the regular CDN url
                return "https://media.discordapp.net/stickers/" + sticker.getId() + ".gif";
            case APNG: // served as .png, JDA uses .apng which doesn't exist
                return String.format(MessageSticker.ICON_URL, sticker.getId(), "png");
            default:
                return sticker.getIconUrl();
        }
    }

    private boolean handleMessageAddons(GuildMessageReceivedEvent event, DiscordGuildMessagePreProcessEvent preEvent, List<Role> selectedRoles, Role topRole, String url) {
        // apply regex filters to url
        for (Map.Entry<Pattern, String> entry : DiscordSRV.getPlugin().getDiscordRegexes().entrySet()) {
            url = entry.getKey().matcher(url).replaceAll(entry.getValue());
            if (StringUtils.isBlank(url)) {
                DiscordSRV.debug(Debug.DISCORD_TO_MINECRAFT, "Not processing Discord message addon because its URL was cleared by a filter: " + entry.getKey().pattern());
                return false;
            }
        }

        // get the correct format message
        String destinationGameChannelNameForTextChannel = DiscordSRV.getPlugin().getDestinationGameChannelNameForTextChannel(event.getChannel());
        String format = MessageFormatResolver.getMessageFormat(selectedRoles, destinationGameChannelNameForTextChannel);

        Component component = applyFormattingAndConvertToComponent(format, MessageUtil.plainTextToComponent(url), event, selectedRoles, topRole, "show", false);

        DiscordGuildMessagePostProcessEvent postEvent = DiscordSRV.api.callEvent(new DiscordGuildMessagePostProcessEvent(event, preEvent.isCancelled(), component));
        if (postEvent.isCancelled()) {
            DiscordSRV.debug(Debug.DISCORD_TO_MINECRAFT, "DiscordGuildMessagePostProcessEvent was cancelled, attachment send aborted");
            return true;
        }
        DiscordSRV.getPlugin().broadcastMessageToMinecraftServer(DiscordSRV.getPlugin().getDestinationGameChannelNameForTextChannel(event.getChannel()), postEvent.getMinecraftMessage(), event.getAuthor());
        return false;
    }

    static String getTopRoleAlias(Role role, Map<String, String> aliases, Function<String, String> escape) {
        if (role == null) return "";
        String name = role.getName();
        // aliases come from the config and may contain formatting, the role's name may not
        String alias = aliases.getOrDefault(role.getId(), aliases.get(name.toLowerCase()));
        return alias != null ? alias : escape.apply(name);
    }

    private String applyFormattingAndKeepLegacy(
            String format,
            String message,
            GuildMessageReceivedEvent event,
            List<Role> selectedRoles,
            String emojiBehavior,
            boolean hideEmoji
    ) {
        format = applyFormatting(format, event, selectedRoles, emojiBehavior, hideEmoji);
        return format.replace("%message%", message);
    }

    private static final Pattern MESSAGE_MATTER = Pattern.compile("%message%");
    private Component applyFormattingAndConvertToComponent(
            String format,
            Component messageComponent,
            GuildMessageReceivedEvent event,
            List<Role> selectedRoles,
            Role topRole,
            String emojiBehavior,
            boolean hideEmoji
    ) {
        boolean originalFormatIsLegacy = MessageUtil.isLegacy(format);
        format = applyFormatting(format, event, selectedRoles, emojiBehavior, hideEmoji);

        TextColor topRoleColor = TextColor.color(topRole != null ? topRole.getColorRaw() : DiscordUtil.DISCORD_DEFAULT_COLOR_RGB);
        return convertFormatToComponent(format, originalFormatIsLegacy, topRoleColor, messageComponent);
    }

    static Component convertFormatToComponent(String format, boolean originalFormatIsLegacy, TextColor topRoleColor, Component messageComponent) {
        Component component;
        if (originalFormatIsLegacy) {
            format = format.replace("%toprolecolor%", LegacyComponentSerializer.SECTION_CHAR + topRoleColor.asHexString());
            component = MessageUtil.toComponent(format, true)
                    .replaceText(
                            TextReplacementConfig.builder()
                                    .match(MESSAGE_MATTER)
                                    .replacement(messageComponent)
                                    .build()
                    );
        } else {
            // MiniMessage will throw unless these are stripped
            format = MessageUtil.stripLegacySectionOnly(format);

            format = format
                    .replace("%toprolecolor%", "<toprolecolor>")
                    .replace("%message%", "<message>");
            component = MiniMessage.miniMessage().deserialize(
                    format,
                    TagResolver.builder()
                            .tag("toprolecolor", Tag.styling(topRoleColor))
                            .tag("message", Tag.inserting(messageComponent))
                            .build()
            );
        }

        return component;
    }

    private String applyFormatting(String format, GuildMessageReceivedEvent event, List<Role> selectedRoles, String emojiBehavior, boolean hideEmoji) {
        format = replacePlaceholders(format, event, selectedRoles);

        if (emojiBehavior.equalsIgnoreCase("show")) {
            // emojis already exist as unicode
        } else if (hideEmoji) {
            format = EmojiParser.removeAllEmojis(format);
        } else {
            format = EmojiParser.parseToAliases(format);
        }

        // apply regex filters
        for (Map.Entry<Pattern, String> entry : DiscordSRV.getPlugin().getDiscordRegexes().entrySet()) {
            format = entry.getKey().matcher(format).replaceAll(entry.getValue());
        }

        // translate legacy color codes, if any
        format = MessageUtil.translateLegacy(format);
        return format;
    }

    private String replacePlaceholders(String input, GuildMessageReceivedEvent event, List<Role> selectedRoles) {
        boolean isLegacy = MessageUtil.isLegacy(input);
        Function<String, String> escape = placeholderEscaper(isLegacy);

        OfflinePlayer authorPlayer = null;
        UUID authorLinkedUuid = DiscordSRV.getPlugin().getAccountLinkManager().getUuid(event.getAuthor().getId());
        if (authorLinkedUuid != null) authorPlayer = Bukkit.getOfflinePlayer(authorLinkedUuid);
        input = PlaceholderUtil.replacePlaceholders(input, authorPlayer);

        return input.replace("%channelname%", escape.apply(event.getChannel().getName()))
                .replace("%name%", escape.apply(MessageUtil.strip(event.getMember() != null ? event.getMember().getEffectiveName() : event.getAuthor().getName())))
                .replace("%username%", escape.apply(MessageUtil.strip(event.getAuthor().getName())))
                .replace("%userid%", event.getAuthor().getId())
                .replace("%linkedname%", linkedNamePlaceholder(authorPlayer, isLegacy))
                .replace("%toprole%", escape.apply(DiscordUtil.getRoleName(!selectedRoles.isEmpty() ? selectedRoles.get(0) : null)))
                .replace("%toproleinitial%", !selectedRoles.isEmpty() ? escape.apply(DiscordUtil.getRoleName(selectedRoles.get(0)).substring(0, 1)) : "")
                .replace("%toprolealias%", getTopRoleAlias(!selectedRoles.isEmpty() ? selectedRoles.get(0) : null, DiscordSRV.getPlugin().getRoleAliases(), escape))
                .replace("%allroles%", escape.apply(DiscordUtil.getFormattedRoles(selectedRoles)))
                .replace("%reply%", replaceReplyPlaceholders(LangUtil.Message.CHAT_TO_MINECRAFT_REPLY.toString(), event.getMessage().getReferencedMessage(), isLegacy))
                .replace("\\~", "~") // get rid of escaped characters, since Minecraft doesn't use markdown
                .replace("\\*", "*") // get rid of escaped characters, since Minecraft doesn't use markdown
                .replace("\\_", "_"); // get rid of escaped characters, since Minecraft doesn't use markdown
    }

    /**
     * Escaping for untrusted values that get placed into a format, which is parsed as MiniMessage unless it is legacy.
     */
    static Function<String, String> placeholderEscaper(boolean isLegacy) {
        return isLegacy ? str -> str : MessageUtil::escapeMiniTokens;
    }

    /**
     * Resolves the Minecraft name of a linked account for the %linkedname% placeholder.
     *
     * @param linkedPlayer the linked player, or null if the Discord author isn't linked
     * @param isLegacy whether the format is legacy
     * @return the escaped Minecraft name, or an empty string if there is no known linked player name
     */
    static String linkedNamePlaceholder(OfflinePlayer linkedPlayer, boolean isLegacy) {
        if (linkedPlayer == null) return "";
        String name = PrettyUtil.beautifyUsername(linkedPlayer, "", false);
        if (StringUtils.isBlank(name)) return "";
        return placeholderEscaper(isLegacy).apply(MessageUtil.strip(name));
    }

    /**
     * @param isLegacy if the format the reply is placed into is legacy, regardless of the reply format itself
     */
    private String replaceReplyPlaceholders(String format, Message repliedMessage, boolean isLegacy) {
        if (repliedMessage == null) {
            return "";
        }

        Component reserialized = MessageUtil.reserializeToMinecraftBasedOnConfig(repliedMessage.getContentRaw());
        final String repliedUserName = repliedMessage.getMember() != null ? repliedMessage.getMember().getEffectiveName() : repliedMessage.getAuthor().getName();

        return replaceReplyPlaceholders(format, isLegacy, repliedUserName, repliedMessage.getAuthor().getName(), repliedMessage.getAuthor().getId(), reserialized);
    }

    static String replaceReplyPlaceholders(String format, boolean isLegacy, String name, String username, String userId, Component message) {
        Function<String, String> escape = placeholderEscaper(isLegacy);
        // plain text, since MiniMessage#serialize already escapes and escaping twice makes tags active again
        String messageContent = isLegacy ? MessageUtil.toLegacy(message) : escape.apply(PlainTextComponentSerializer.plainText().serialize(message));

        return format.replace("%name%", escape.apply(MessageUtil.strip(name)))
                .replace("%username%", escape.apply(MessageUtil.strip(username)))
                .replace("%userid%", userId)
                .replace("%message%", messageContent);
    }

    private boolean processPlayerListCommand(GuildMessageReceivedEvent event, String message) {
        if (!DiscordSRV.config().getBoolean("DiscordChatChannelListCommandEnabled")) return false;
        if (!StringUtils.trimToEmpty(message).equalsIgnoreCase(DiscordSRV.config().getString("DiscordChatChannelListCommandMessage"))) return false;

        int expiration = DiscordSRV.config().getInt("DiscordChatChannelListCommandExpiration") * 1000;
        String playerListMessage;
        if (PlayerUtil.getOnlinePlayers(true).isEmpty()) {
            playerListMessage = PlaceholderUtil.replacePlaceholdersToDiscord(LangUtil.Message.PLAYER_LIST_COMMAND_NO_PLAYERS.toString());
        } else {
            playerListMessage = LangUtil.Message.PLAYER_LIST_COMMAND.toString().replace("%playercount%", PlayerUtil.getOnlinePlayers(true).size() + "/" + Bukkit.getMaxPlayers());
            playerListMessage = PlaceholderUtil.replacePlaceholdersToDiscord(playerListMessage);
            playerListMessage += "\n```\n";

            StringJoiner players = new StringJoiner(LangUtil.Message.PLAYER_LIST_COMMAND_ALL_PLAYERS_SEPARATOR.toString());

            List<String> playerList = new LinkedList<>();
            for (Player player : PlayerUtil.getOnlinePlayers(true)) {
                String userPrimaryGroup = VaultHook.getPrimaryGroup(player);
                boolean hasGoodGroup = StringUtils.isNotBlank(userPrimaryGroup);
                // capitalize the first letter of the user's primary group to look neater
                if (hasGoodGroup) userPrimaryGroup = userPrimaryGroup.substring(0, 1).toUpperCase() + userPrimaryGroup.substring(1);

                String playerFormat = LangUtil.Message.PLAYER_LIST_COMMAND_PLAYER.toString()
                        .replace("%username%", player.getName())
                        .replace("%displayname%", MessageUtil.strip(player.getDisplayName()))
                        .replace("%primarygroup%", userPrimaryGroup)
                        .replace("%world%", player.getWorld().getName())
                        .replace("%worldalias%", MessageUtil.strip(DiscordSRV.getPlugin().getWorldAlias(player.getWorld().getName())));

                // use PlaceholderAPI if available
                playerFormat = PlaceholderUtil.replacePlaceholdersToDiscord(playerFormat, player);
                playerList.add(playerFormat);
            }

            playerList.sort(Comparator.naturalOrder());
            for (String playerFormat : playerList) {
                players.add(playerFormat);
            }
            playerListMessage += players.toString();

            if (playerListMessage.length() > 1996) playerListMessage = playerListMessage.substring(0, 1993) + "...";
            playerListMessage += "\n```";
        }

        DiscordChatChannelListCommandMessageEvent listCommandMessageEvent = DiscordSRV.api.callEvent(
                new DiscordChatChannelListCommandMessageEvent(event.getChannel(), event.getGuild(), message, event, playerListMessage, expiration, DiscordChatChannelListCommandMessageEvent.Result.SEND_RESPONSE));
        switch (listCommandMessageEvent.getResult()) {
            case SEND_RESPONSE:
                DiscordUtil.sendMessage(event.getChannel(), listCommandMessageEvent.getPlayerListMessage(), listCommandMessageEvent.getExpiration());

                // expire message after specified time
                if (listCommandMessageEvent.getExpiration() > 0 && DiscordSRV.config().getBoolean("DiscordChatChannelListCommandExpirationDeleteRequest")) {
                    event.getMessage().delete().queueAfter(listCommandMessageEvent.getExpiration(), TimeUnit.MILLISECONDS);
                }
                return true;
            case NO_ACTION:
                return true;
            case TREAT_AS_REGULAR_MESSAGE:
                return false;
        }
        return true;
    }

    private final boolean useFeedbackForwardingSender = PaperForwardingCommandSender.isSenderExists();

    /**
     * @param command the command, including arguments
     * @param list the commands that are allowed, or the ones that are denied if {@code isBlacklist} is true
     */
    static boolean isConsoleCommandAllowed(String command, List<String> list, boolean isBlacklist) {
        String label = command.trim().split("\\s+", 2)[0];
        if (!isBlacklist) {
            // must be listed as is: "plugin:command" can be a different command than "command"
            return list.stream().anyMatch(label::equalsIgnoreCase);
        }

        // other ways to run a denied command have to be denied too, such as "minecraft:op" or "/op" for "op"
        String withoutSlash = StringUtils.removeStart(label, "/");
        String withoutNamespace = withoutSlash.substring(withoutSlash.lastIndexOf(':') + 1);
        return list.stream().noneMatch(denied -> denied.equalsIgnoreCase(label)
                || denied.equalsIgnoreCase(withoutSlash)
                || denied.equalsIgnoreCase(withoutNamespace));
    }

    private boolean processConsoleCommand(GuildMessageReceivedEvent event, String message) {
        if (!DiscordSRV.config().getBoolean("DiscordChatChannelConsoleCommandEnabled")) return false;

        String prefix = DiscordSRV.config().getString("DiscordChatChannelConsoleCommandPrefix");
        if (prefix.isEmpty()) return false;
        if (!StringUtils.startsWithIgnoreCase(message, prefix)) return false;
        String command = message.substring(prefix.length()).trim();

        // check if user has a role able to use this
        Set<String> rolesAllowedToConsole = new HashSet<>();
        rolesAllowedToConsole.addAll(DiscordSRV.config().getStringList("DiscordChatChannelConsoleCommandRolesAllowed"));
        rolesAllowedToConsole.addAll(DiscordSRV.config().getStringList("DiscordChatChannelConsoleCommandWhitelistBypassRoles"));
        boolean allowed = event.isWebhookMessage() || DiscordUtil.memberHasRole(event.getMember(), rolesAllowedToConsole);
        if (!allowed) {
            // tell user that they have no permission
            if (DiscordSRV.config().getBoolean("DiscordChatChannelConsoleCommandNotifyErrors")) {
                String e = LangUtil.Message.CHAT_CHANNEL_COMMAND_ERROR.toString()
                        .replace("%user%", event.getAuthor().getName())
                        .replace("%error%", "no permission");
                event.getAuthor().openPrivateChannel().queue(dm -> {
                    dm.sendMessage(e).queue(null, t -> {
                        DiscordSRV.debug(Debug.DISCORD_TO_MINECRAFT, "Failed to send DM to " + event.getAuthor() + ": " + t.getMessage());
                        event.getChannel().sendMessage(e).queue();
                    });
                }, t -> {
                    DiscordSRV.debug(Debug.DISCORD_TO_MINECRAFT, "Failed to open DM conversation with " + event.getAuthor() + ": " + t.getMessage());
                    event.getChannel().sendMessage(e).queue();
                });
            }
            return true;
        }

        // check if user has a role that can bypass the white/blacklist
        boolean canBypass = false;
        for (String roleName : DiscordSRV.config().getStringList("DiscordChatChannelConsoleCommandWhitelistBypassRoles")) {
            boolean isAble = DiscordUtil.memberHasRole(event.getMember(), Collections.singleton(roleName));
            canBypass = isAble || canBypass;
        }

        // check if requested command is white/blacklisted
        boolean commandIsAbleToBeUsed;

        if (canBypass) {
            commandIsAbleToBeUsed = true;
        } else {
            // Check the white/black list
            boolean whitelistActsAsBlacklist = DiscordSRV.config().getBoolean("DiscordChatChannelConsoleCommandWhitelistActsAsBlacklist");
            List<String> commandsToCheck = DiscordSRV.config().getStringList("DiscordChatChannelConsoleCommandWhitelist");

            commandIsAbleToBeUsed = isConsoleCommandAllowed(command, commandsToCheck, whitelistActsAsBlacklist);
        }

        if (!commandIsAbleToBeUsed) {
            // tell user that the command is not able to be used
            if (DiscordSRV.config().getBoolean("DiscordChatChannelConsoleCommandNotifyErrors")) {
                String e = LangUtil.Message.CHAT_CHANNEL_COMMAND_ERROR.toString()
                        .replace("%user%", event.getAuthor().getName())
                        .replace("%error%", "command is not able to be used");
                event.getAuthor().openPrivateChannel().queue(dm -> {
                    dm.sendMessage(e).queue(null, t -> {
                        DiscordSRV.debug(Debug.DISCORD_TO_MINECRAFT, "Failed to send DM to " + event.getAuthor() + ": " + t.getMessage());
                        event.getChannel().sendMessage(e).queue();
                    });
                }, t -> {
                    DiscordSRV.debug(Debug.DISCORD_TO_MINECRAFT, "Failed to open DM conversation with " + event.getAuthor() + ": " + t.getMessage());
                    event.getChannel().sendMessage(e).queue();
                });
            }
            return true;
        }

        // log command to console log file, if this fails the command is not executed for safety reasons unless this is turned off
        File logFile = DiscordSRV.getPlugin().getLogFile();
        if (logFile != null) {
            try {
                FileUtils.writeStringToFile(
                    logFile,
                    "[" + TimeUtil.timeStamp() + " | ID " + event.getAuthor().getId() + "] " + event.getAuthor().getName() + ": " + event.getMessage().getContentRaw() + System.lineSeparator(),
                    StandardCharsets.UTF_8,
                    true
                );
            } catch (IOException e) {
                DiscordSRV.error(LangUtil.InternalMessage.ERROR_LOGGING_CONSOLE_ACTION + " " + logFile.getAbsolutePath() + ": " + e.getMessage());
                if (DiscordSRV.config().getBoolean("CancelConsoleCommandIfLoggingFailed")) return true;
            }
        }

        DiscordConsoleCommandPreProcessEvent consoleEvent = DiscordSRV.api.callEvent(new DiscordConsoleCommandPreProcessEvent(event, command, false));

        // Stop the command from being run if an API user cancels the event
        if (consoleEvent.isCancelled()) return true;

        // It uses the command from the consoleEvent in case the API user wants to hijack/change it
        // at this point, the user has permission to run commands at all and is able to run the requested command, so do it
        SchedulerUtil.runTask(DiscordSRV.getPlugin(), () -> {
            CommandSender preferredSender;

            if (useFeedbackForwardingSender)
                preferredSender = new PaperForwardingCommandSender(event).getFeedbackSender();
            else
                preferredSender = new CommandSenderDynamicProxy(Bukkit.getConsoleSender(), event).getProxy();

            CommandUtil.dispatchCommand(preferredSender, consoleEvent.getCommand());
        });

        DiscordSRV.api.callEvent(new DiscordConsoleCommandPostProcessEvent(event, consoleEvent.getCommand(), false));
        return true;
    }

}
