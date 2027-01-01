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

import github.scarsz.configuralize.DynamicConfig;
import github.scarsz.configuralize.Language;
import github.scarsz.discordsrv.DiscordSRV;
import github.scarsz.discordsrv.objects.MessageFormat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

public class MessageFormatResolverTest {

    @Test
    public void readsMessageExpiration(@TempDir Path directory) throws Exception {
        Path messagesFile = directory.resolve("messages.yml");
        Files.write(messagesFile, Arrays.asList(
                "MinecraftPlayerJoinMessage:",
                "  Enabled: true",
                "  MessageExpiration: 15",
                "  Content: \"hello\""
        ));

        DynamicConfig config = new DynamicConfig(Language.EN);
        config.addSource(DiscordSRV.class, "messages", messagesFile.toFile());
        config.loadAll();

        MessageFormat format = MessageFormatResolver.getMessageFromConfiguration(config, "MinecraftPlayerJoinMessage");

        assertNotNull(format);
        assertEquals(15, format.getMessageExpiration());
    }

}
