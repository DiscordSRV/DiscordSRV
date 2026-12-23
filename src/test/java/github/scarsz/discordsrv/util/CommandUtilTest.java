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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

public class CommandUtilTest {

    private final List<String> attempts = new ArrayList<>();

    private boolean dispatch(String command, String recognizedName) {
        return CommandUtil.dispatchCommand(command, c -> {
            attempts.add(c);
            return c.trim().split("\\s+")[0].equals(recognizedName);
        });
    }

    @Test
    public void retriesWithLowercaseName() {
        assertTrue(dispatch("Op Bob", "op"));
        assertEquals(Arrays.asList("Op Bob", "op Bob"), attempts);
    }

    @Test
    public void recognizedCommandRunsOnce() {
        assertTrue(dispatch("MyCommand Bob", "MyCommand"));
        assertEquals(Collections.singletonList("MyCommand Bob"), attempts);
    }

    @Test
    public void unknownLowercaseCommandIsNotRetried() {
        assertFalse(dispatch("unknown Bob", "op"));
        assertEquals(Collections.singletonList("unknown Bob"), attempts);
    }

    @Test
    public void unknownCommandIsRetriedOnlyOnce() {
        assertFalse(dispatch("Unknown Bob", "op"));
        assertEquals(Arrays.asList("Unknown Bob", "unknown Bob"), attempts);
    }

    @Test
    public void onlyNameIsLowercased() {
        assertEquals("time set Day", CommandUtil.lowercaseCommandName("Time set Day"));
        assertEquals("minecraft:op Bob", CommandUtil.lowercaseCommandName("Minecraft:OP Bob"));
        assertEquals("  op\tBob", CommandUtil.lowercaseCommandName("  Op\tBob"));
        assertEquals("stop", CommandUtil.lowercaseCommandName("STOP"));
        assertEquals("", CommandUtil.lowercaseCommandName(""));
    }

}
