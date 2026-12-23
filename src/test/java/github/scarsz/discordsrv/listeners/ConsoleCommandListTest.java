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

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

public class ConsoleCommandListTest {

    private static final List<String> LIST = Arrays.asList("op", "Stop", "essentials:ban", "/set");

    @Test
    public void blacklistDeniesEveryFormOfACommand() {
        for (String command : new String[]{"op", "op Bob", "OP Bob", "minecraft:op Bob", "Minecraft:Op Bob", "/op Bob", "/minecraft:op Bob",
                " op Bob", "op\tBob", "op\nBob", "stop", "bukkit:STOP", "essentials:ban Bob", "/set stone", "//set stone"}) {
            assertFalse(DiscordChatListener.isConsoleCommandAllowed(command, LIST, true), command);
        }
    }

    @Test
    public void blacklistAllowsOtherCommands() {
        for (String command : new String[]{"list", "opinion", "deop Bob", "say op", "say minecraft:op", "minecraft:list", "ban Bob", "set stone"}) {
            assertTrue(DiscordChatListener.isConsoleCommandAllowed(command, LIST, true), command);
        }
    }

    @Test
    public void whitelistOnlyAllowsListedCommands() {
        assertTrue(DiscordChatListener.isConsoleCommandAllowed("op Bob", LIST, false));
        assertTrue(DiscordChatListener.isConsoleCommandAllowed("OP Bob", LIST, false));
        assertTrue(DiscordChatListener.isConsoleCommandAllowed("essentials:ban Bob", LIST, false));
        for (String command : new String[]{"list", "say op", "minecraft:op Bob", "ban Bob", "/op Bob", ""}) {
            assertFalse(DiscordChatListener.isConsoleCommandAllowed(command, LIST, false), command);
        }
    }

    @Test
    public void emptyList() {
        assertTrue(DiscordChatListener.isConsoleCommandAllowed("op", Collections.emptyList(), true));
        assertFalse(DiscordChatListener.isConsoleCommandAllowed("op", Collections.emptyList(), false));
    }

}
