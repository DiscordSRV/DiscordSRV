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

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * There are only 10000 link codes, so a Discord user must not be able to try them one after another.
 */
public class LinkCodeGuard {

    private static final int MAX_WRONG_CODES = 5;

    private final Cache<String, Integer> wrongCodes = CacheBuilder.newBuilder()
            .expireAfterWrite(10, TimeUnit.MINUTES)
            .build();

    /**
     * @return the player the code belongs to, or null if it is unknown
     * or this Discord user has sent too many unknown codes in the last 10 minutes
     */
    public UUID findOwner(Map<String, UUID> codes, String code, String discordId) {
        int wrong = wrongCodes.asMap().getOrDefault(discordId, 0);
        if (wrong >= MAX_WRONG_CODES) return null;

        UUID uuid = codes.get(code);
        // only four digits can be a guess, anything else is chatter in the link channel
        if (uuid == null && code.length() == 4) wrongCodes.put(discordId, wrong + 1);
        return uuid;
    }

}
