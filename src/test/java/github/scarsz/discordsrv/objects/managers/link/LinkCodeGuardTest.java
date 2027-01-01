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

package github.scarsz.discordsrv.objects.managers.link;

import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class LinkCodeGuardTest {

    private final UUID player = UUID.randomUUID();
    private final Map<String, UUID> codes = Collections.singletonMap("1234", player);
    private final LinkCodeGuard guard = new LinkCodeGuard();

    @Test
    void stopsAfterFiveWrongCodes() {
        for (int i = 0; i < 5; i++) assertNull(guard.findOwner(codes, "000" + i, "guesser"));

        assertNull(guard.findOwner(codes, "1234", "guesser"));
        assertEquals(player, guard.findOwner(codes, "1234", "other user"));
    }

    @Test
    void chatterIsNotCounted() {
        for (int i = 0; i < 20; i++) assertNull(guard.findOwner(codes, i % 2 == 0 ? "" : "12", "talker"));

        assertEquals(player, guard.findOwner(codes, "1234", "talker"));
    }

}
