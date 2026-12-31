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
import org.junit.jupiter.api.io.TempDir;
import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

public class ConfigUtilTest {

    @Test
    public void recognizesBackups() {
        assertTrue(ConfigUtil.isBackup("config.yml-build.1.30.0.old"));
        assertTrue(ConfigUtil.isBackup("alerts.yml-build.invalidversion.old-1700000000000"));
        assertTrue(ConfigUtil.isBackup("English.config.yml"));
    }

    @Test
    public void ignoresOtherFiles() {
        assertFalse(ConfigUtil.isBackup("config.yml"));
        assertFalse(ConfigUtil.isBackup("accounts.aof"));
        assertFalse(ConfigUtil.isBackup("backup.config.yml"));
        assertFalse(ConfigUtil.isBackup("English.notes.yml"));
        assertFalse(ConfigUtil.isBackup("config.yml-build.1.30.0.old.txt"));
    }

    @Test
    public void archivingKeepsExistingFiles(@TempDir Path folder) throws IOException {
        Path archive = folder.resolve("archive");
        Path config = folder.resolve("config.yml");

        Files.write(config, "first".getBytes());
        Path first = ConfigUtil.archive(config.toFile(), archive.toFile(), "English.config.yml").toPath();
        Files.write(config, "second".getBytes());
        Path second = ConfigUtil.archive(config.toFile(), archive.toFile(), "English.config.yml").toPath();

        assertFalse(Files.exists(config));
        assertNotEquals(first, second);
        assertEquals("first", new String(Files.readAllBytes(first)));
        assertEquals("second", new String(Files.readAllBytes(second)));
    }

    @Test
    public void readsIndentedValues() {
        assertOptionsKept(
                "Channels: {",
                "  \"global\": \"1\",",
                "  \"staff\": \"2\"",
                "}",
                "",
                "MinecraftPlayerJoinMessage:",
                "  Enabled: true",
                "",
                "  Content: \"joined\"",
                "# comment",
                "Debug: []"
        );
    }

    @Test
    public void readsListsWithoutIndentation() {
        assertOptionsKept(
                "DiscordGameStatus:",
                "- \"playing Minecraft\"",
                "- \"watching https://example.com\"",
                "",
                "Alerts:",
                "- Trigger: /gamemode",
                "  Channel: gamemode",
                "",
                "- Trigger: /me",
                "  Channel: me",
                "Debug: []"
        );
    }

    @Test
    public void readsBracketsOnTheirOwnLine() {
        assertOptionsKept(
                "DiscordGameStatus: [",
                "  \"playing Minecraft\",",
                "  \"watching you\"",
                "]",
                "",
                "DiscordConsoleChannelLevels: [",
                "info,",
                "warn",
                "]",
                "Channels: {",
                "\"global\": \"1\",",
                "\"staff\": \"2\"",
                "}",
                "Debug: []"
        );
    }

    private static void assertOptionsKept(String... configLines) {
        String options = ConfigUtil.readOptions(Arrays.asList(configLines)).entrySet().stream()
                .map(option -> option.getKey() + ": " + option.getValue())
                .collect(Collectors.joining("\n"));

        Object expected = new Yaml().load(String.join("\n", configLines));
        assertEquals(expected, new Yaml().load(options));
    }

}
