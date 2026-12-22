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

package github.scarsz.discordsrv.test;

import github.scarsz.discordsrv.util.NamedValueFormatter;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

public class NamedValueFormatterTest {

    @Test
    public void valuesAreInsertedLiterally() {
        for (String value : new String[] {"/say hi\\", "costs $5", "$1", "${name}", "C:\\dir\\$x"}) {
            assertEquals("ran: " + value + "!", NamedValueFormatter.format("ran: {command}!", key -> value));
        }
    }

    @Test
    public void escapedCharactersAndUnknownKeysAreKept() {
        assertEquals("$5 {other}", NamedValueFormatter.format("\\$5 {other}", "name", "value"));
    }

}
