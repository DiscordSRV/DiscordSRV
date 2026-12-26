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

package github.scarsz.discordsrv.util;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import org.bukkit.command.CommandSender;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

public class PaperMessageUtilTest {

    private static ClickEvent clickAfterFiltering(ClickEvent clickEvent) {
        return PaperMessageUtil.removeInvalidClickEvents(Component.text("text").clickEvent(clickEvent)).clickEvent();
    }

    @Test
    public void sendsHoverAndClickEvents() {
        Component message = Component.text("name")
                .hoverEvent(HoverEvent.showText(Component.text("hover")))
                .append(Component.text("link").clickEvent(ClickEvent.openUrl("https://example.com")));

        List<Object> received = new ArrayList<>();
        CommandSender sender = (CommandSender) Proxy.newProxyInstance(getClass().getClassLoader(), new Class[]{CommandSender.class}, (proxy, method, args) -> {
            if (method.getName().equals("sendMessage")) received.add(args[0]);
            return null;
        });

        assertTrue(PaperMessageUtil.sendMessage(sender, PaperMessageUtil.toNative(message)));
        assertEquals(1, received.size());
        assertEquals(message.compact(), ((Component) received.get(0)).compact());
    }

    @Test
    public void keepsValidClickEvents() {
        for (ClickEvent clickEvent : Arrays.asList(
                ClickEvent.openUrl("https://example.com/path?query=1#fragment"),
                ClickEvent.openUrl("HTTP://example.com"),
                ClickEvent.runCommand("/discord link"),
                ClickEvent.suggestCommand("/msg Name "),
                ClickEvent.changePage(1),
                ClickEvent.copyToClipboard("§ is fine here")
        )) {
            assertEquals(clickEvent, clickAfterFiltering(clickEvent));
        }
    }

    @Test
    public void removesInvalidClickEvents() {
        for (ClickEvent clickEvent : Arrays.asList(
                ClickEvent.openUrl("example.com"),
                ClickEvent.openUrl("ftp://example.com"),
                ClickEvent.openUrl("https://example.com/a|b"),
                ClickEvent.openFile("file.txt"),
                ClickEvent.runCommand("/say §aHello"),
                ClickEvent.suggestCommand("two\nlines"),
                ClickEvent.changePage(0)
        )) {
            assertNull(clickAfterFiltering(clickEvent), clickEvent.toString());
        }
    }

    @Test
    public void removesInvalidClickEventsFromNestedComponents() {
        Component invalid = Component.text("invalid").clickEvent(ClickEvent.openUrl("example.com"));
        Component valid = Component.text("invalid");

        assertEquals(
                Component.text("child").append(valid),
                PaperMessageUtil.removeInvalidClickEvents(Component.text("child").append(invalid))
        );
        assertEquals(
                Component.text("hover").hoverEvent(HoverEvent.showText(valid)),
                PaperMessageUtil.removeInvalidClickEvents(Component.text("hover").hoverEvent(HoverEvent.showText(invalid)))
        );
        assertEquals(
                Component.translatable("chat.type.text", valid, Component.text("text")),
                PaperMessageUtil.removeInvalidClickEvents(Component.translatable("chat.type.text", invalid, Component.text("text")))
        );
    }

    @Test
    public void addsMissingSchemeToUrls() {
        assertEquals(
                Component.text("example.com").clickEvent(ClickEvent.openUrl("https://example.com")),
                MessageUtil.plainTextToComponent("example.com").compact()
        );
        assertEquals(
                Component.text("http://example.com/path").clickEvent(ClickEvent.openUrl("http://example.com/path")),
                MessageUtil.plainTextToComponent("http://example.com/path").compact()
        );
    }

}
