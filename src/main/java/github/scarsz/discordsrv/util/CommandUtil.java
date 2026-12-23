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

import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;

import java.util.Locale;
import java.util.function.Predicate;

public class CommandUtil {

    /**
     * Dispatches the given command, retrying with the command's name in lowercase if the server didn't recognize it.
     * Newer Paper versions match command names case-sensitively, and silently return false when there is no match.
     *
     * @return whether the server recognized the command
     */
    public static boolean dispatchCommand(CommandSender sender, String command) {
        return dispatchCommand(command, c -> Bukkit.getServer().dispatchCommand(sender, c));
    }

    static boolean dispatchCommand(String command, Predicate<String> dispatcher) {
        // as typed first, plugins are able to register commands with capital letters
        if (dispatcher.test(command)) return true;

        String lowercased = lowercaseCommandName(command);
        return !lowercased.equals(command) && dispatcher.test(lowercased);
    }

    /**
     * Lowercases only the command's name, arguments (such as player names) are left as they are
     */
    static String lowercaseCommandName(String command) {
        int start = 0;
        while (start < command.length() && Character.isWhitespace(command.charAt(start))) start++;
        int end = start;
        while (end < command.length() && !Character.isWhitespace(command.charAt(end))) end++;
        return command.substring(0, end).toLowerCase(Locale.ROOT) + command.substring(end);
    }

}
