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

import org.junit.jupiter.api.Test;

import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;

class MentionPatternTest {
    private final Pattern pattern = MentionPattern.compile("Alex");

    @Test
    void leavesLongerNamesEmailAddressesAndDiscordMarkupAlone() {
        String message = "@Alexander @Alex_2 @Alex.fox @Alex-fox @Alexé mail@Alex.org <@Alex>";
        assertEquals(message, pattern.matcher(message).replaceAll("MATCH"));
    }

    @Test
    void matchesWholeNamesIncludingNextToPunctuation() {
        assertEquals("MATCH, (MATCH) MATCH.", pattern.matcher("@Alex, (@ALEX) @alex.").replaceAll("MATCH"));
        assertEquals("MATCH @A1B", MentionPattern.compile("A.B").matcher("@A.B @A1B").replaceAll("MATCH"));
        assertEquals("MATCH!", MentionPattern.compile("Team Red").matcher("@Team Red!").replaceAll("MATCH"));
    }
}
