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

package github.scarsz.discordsrv.modules.alerts;

import alexh.weak.Dynamic;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

public class AlertListenerTest {

    private static final String CLASS_NAME = "org.bukkit.event.player.PlayerFishEvent";
    private static final String NAME = "PlayerFishEvent";

    @Test
    public void matchesEventTriggers() {
        assertTrue(AlertListener.matchesTrigger(CLASS_NAME, CLASS_NAME, NAME, null));
        assertTrue(AlertListener.matchesTrigger("playerfishevent", CLASS_NAME, NAME, null));
        assertFalse(AlertListener.matchesTrigger("PlayerJoinEvent", CLASS_NAME, NAME, null));
        assertFalse(AlertListener.matchesTrigger(null, CLASS_NAME, NAME, null));
    }

    @Test
    public void matchesCommandTriggers() {
        assertTrue(AlertListener.matchesTrigger("/me", CLASS_NAME, NAME, "me"));
        assertFalse(AlertListener.matchesTrigger("/me", CLASS_NAME, NAME, "message"));
        assertFalse(AlertListener.matchesTrigger("/me", CLASS_NAME, NAME, null));
    }

    @Test
    public void parsesCommands() {
        assertEquals("discord help a:b", AlertListener.stripCommandNamespace("discordsrv:discord help a:b"));
        assertEquals("discord", AlertListener.stripCommandNamespace("discord"));
        assertEquals("", AlertListener.stripCommandNamespace(""));
        assertEquals("gamemode", AlertListener.getCommandBase("GameMode creative"));
        assertNull(AlertListener.getCommandBase(""));
        assertNull(AlertListener.getCommandBase(null));
    }

    @Test
    public void extractsAlertCommands() {
        Map<String, Object> alert = new HashMap<>();
        alert.put("Commands", Arrays.asList("say hello", " ", "", "co rollback radius:#global user:${#event.getPlayer().name}"));
        assertEquals(
                Arrays.asList("say hello", "co rollback radius:#global user:${#event.getPlayer().name}"),
                AlertListener.getAlertCommands(Dynamic.from(alert))
        );

        alert.put("Commands", "say single command");
        assertEquals(
                Collections.singletonList("say single command"),
                AlertListener.getAlertCommands(Dynamic.from(alert))
        );

        alert.remove("Commands");
        assertTrue(AlertListener.getAlertCommands(Dynamic.from(alert)).isEmpty());
        assertTrue(AlertListener.getAlertCommands(null).isEmpty());
    }

}
