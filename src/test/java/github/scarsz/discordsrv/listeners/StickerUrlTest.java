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

import net.dv8tion.jda.api.entities.MessageSticker;
import org.junit.jupiter.api.Test;

import java.util.Collections;

import static org.junit.jupiter.api.Assertions.*;

public class StickerUrlTest {

    @Test
    public void everyFormatHasAUrl() {
        assertEquals("https://cdn.discordapp.com/stickers/123.png", url(1));
        assertEquals("https://cdn.discordapp.com/stickers/123.png", url(2)); // APNG
        assertEquals("https://cdn.discordapp.com/stickers/123.json", url(3));
        assertEquals("https://media.discordapp.net/stickers/123.gif", url(4));
    }

    private String url(int format) {
        return DiscordChatListener.getStickerUrl(new MessageSticker(123, "name", "description", 0, "",
                MessageSticker.StickerFormat.fromId(format), Collections.emptySet()));
    }

}
