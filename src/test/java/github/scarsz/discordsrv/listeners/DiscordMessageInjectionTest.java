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

import github.scarsz.discordsrv.util.MessageUtil;
import net.dv8tion.jda.api.entities.Role;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.OfflinePlayer;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Regression tests for GHSA-rmvh-v55q-grqv: Discord users being able to put MiniMessage tags into Minecraft chat.
 */
public class DiscordMessageInjectionTest {

    private static final String MINI_FORMAT = "[<aqua>Discord</aqua>] %name%%reply% » %message%";
    private static final String LEGACY_FORMAT = "[§bDiscord§r] %name%%reply% » %message%";
    private static final String REPLY_FORMAT = " (replying to %name%: %message%)";

    private static final String TAG = "<click:run_command:'/op A'>Hi</click>";
    private static final String[] PAYLOADS = {
            TAG,
            "\\" + TAG,
            "\\\\" + TAG,
            "\\\\\\" + TAG,
            "\\\\\\\\" + TAG,
            "<click:run_command:/op Abc>Bob",
            "\\<click:run_command:/op Abc>Bob",
            // valid tags that the previous regex based escaping did not recognize
            "<click:run_command:'/say \"<x>\"'>Hi",
            "<click:run_command:'/op \"A\" <'>Hi",
            "<click:run_command:\"/op A'<b\">Hi",
            "<@<click:run_command:'/op A'>Hi",
            "<<click:run_command:'/op A'>Hi",
            "<hover:show_text:'a'>Hi",
            // harmless text that must not be altered
            "hello", "a < b > c", "<3", "trailing\\", "\\\\", "C:\\dir\\<name>", "¯\\_(ツ)_/¯"
    };

    @Test
    public void escapedTextIsUnchangedPlainText() {
        for (String payload : PAYLOADS) {
            assertInert(payload, MiniMessage.miniMessage().deserialize(MessageUtil.escapeMiniTokens(payload)));
        }
    }

    @Test
    public void messageBody() {
        for (String payload : PAYLOADS) {
            Component message = MessageUtil.plainTextToComponent(payload);
            assertInert("[Discord] Bob » " + payload, render(MINI_FORMAT, "Bob", "", message));
            assertInert("[Discord] Bob » " + payload, render(LEGACY_FORMAT, "Bob", "", message));
        }
    }

    @Test
    public void authorName() {
        for (String payload : PAYLOADS) {
            assertInert("[Discord] " + payload + " » hi", render(MINI_FORMAT, payload, "", Component.text("hi")));
            assertInert("[Discord] " + payload + " » hi", render(LEGACY_FORMAT, payload, "", Component.text("hi")));
        }
    }

    @Test
    public void linkedName() {
        assertEquals("Notch", DiscordChatListener.linkedNamePlaceholder(offlinePlayer("Notch"), false));
        assertEquals("", DiscordChatListener.linkedNamePlaceholder(null, false));
        assertEquals("", DiscordChatListener.linkedNamePlaceholder(offlinePlayer(null), false));

        for (String payload : PAYLOADS) {
            for (String format : new String[]{MINI_FORMAT, LEGACY_FORMAT}) {
                boolean isLegacy = MessageUtil.isLegacy(format);
                String linkedName = DiscordChatListener.linkedNamePlaceholder(offlinePlayer(payload), isLegacy);
                String linkedFormat = format.replace("%name%", linkedName).replace("%reply%", "");
                assertInert("[Discord] " + payload + " » hi", DiscordChatListener.convertFormatToComponent(linkedFormat, isLegacy, NamedTextColor.RED, Component.text("hi")));
            }
        }
    }

    @Test
    public void replyNameAndMessage() {
        for (String payload : PAYLOADS) {
            String expected = "[Discord] Bob (replying to " + payload + ": " + payload + ") » hi";
            for (String format : new String[]{MINI_FORMAT, LEGACY_FORMAT}) {
                String reply = DiscordChatListener.replaceReplyPlaceholders(REPLY_FORMAT, MessageUtil.isLegacy(format), payload, "user", "1", Component.text(payload));
                assertInert(expected, render(format, "Bob", reply, Component.text("hi")));
            }
        }
    }

    @Test
    public void legacyReplyFormatInsideMiniMessageFormat() {
        for (String payload : PAYLOADS) {
            String reply = DiscordChatListener.replaceReplyPlaceholders("§7" + REPLY_FORMAT, false, payload, "user", "1", Component.text(payload));
            assertInert("[Discord] Bob (replying to " + payload + ": " + payload + ") » hi", render(MINI_FORMAT, "Bob", reply, Component.text("hi")));
        }
    }

    @Test
    public void roleAliasKeepsFormattingButRoleNameDoesNot() {
        Function<String, String> escape = DiscordChatListener.placeholderEscaper(false);
        Role role = role("1", "\\" + TAG);

        String name = DiscordChatListener.getTopRoleAlias(role, Collections.emptyMap(), escape);
        assertInert("\\" + TAG, MiniMessage.miniMessage().deserialize(name));

        assertEquals("<red>Admin", DiscordChatListener.getTopRoleAlias(role, Collections.singletonMap("1", "<red>Admin"), escape));
        assertEquals("<red>Admin", DiscordChatListener.getTopRoleAlias(role, Collections.singletonMap(role.getName().toLowerCase(), "<red>Admin"), escape));
        assertEquals("", DiscordChatListener.getTopRoleAlias(null, Collections.emptyMap(), escape));
    }

    @Test
    public void urlsAreStillClickable() {
        Component message = MessageUtil.plainTextToComponent("see https://discordsrv.com/ " + TAG);
        for (String format : new String[]{MINI_FORMAT, LEGACY_FORMAT}) {
            List<ClickEvent> clicks = clickEvents(render(format, "Bob", "", message));
            assertEquals(Collections.singletonList(ClickEvent.openUrl("https://discordsrv.com/")), clicks);
        }
    }

    private static Component render(String format, String name, String reply, Component message) {
        boolean isLegacy = MessageUtil.isLegacy(format);
        format = format.replace("%name%", DiscordChatListener.placeholderEscaper(isLegacy).apply(name)).replace("%reply%", reply);
        return DiscordChatListener.convertFormatToComponent(format, isLegacy, NamedTextColor.RED, message);
    }

    private static void assertInert(String expectedText, Component component) {
        assertEquals(expectedText, PlainTextComponentSerializer.plainText().serialize(component));
        assertEquals(Collections.emptyList(), clickEvents(component), expectedText);
    }

    private static List<ClickEvent> clickEvents(Component component) {
        List<ClickEvent> clicks = new ArrayList<>();
        if (component.clickEvent() != null) clicks.add(component.clickEvent());
        component.children().forEach(child -> clicks.addAll(clickEvents(child)));
        return clicks;
    }

    private static OfflinePlayer offlinePlayer(String name) {
        return (OfflinePlayer) Proxy.newProxyInstance(OfflinePlayer.class.getClassLoader(), new Class[]{OfflinePlayer.class}, (proxy, method, args) -> {
            switch (method.getName()) {
                case "getName": return name;
                case "isOnline": return false;
                default: throw new UnsupportedOperationException(method.getName());
            }
        });
    }

    private static Role role(String id, String name) {
        return (Role) Proxy.newProxyInstance(Role.class.getClassLoader(), new Class[]{Role.class}, (proxy, method, args) -> {
            switch (method.getName()) {
                case "getId": return id;
                case "getName": return name;
                default: throw new UnsupportedOperationException(method.getName());
            }
        });
    }

}
