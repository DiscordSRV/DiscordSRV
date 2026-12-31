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

import com.github.zafarkhaja.semver.Version;
import github.scarsz.configuralize.Language;
import github.scarsz.configuralize.ParseException;
import github.scarsz.configuralize.Provider;
import github.scarsz.configuralize.Source;
import github.scarsz.discordsrv.DiscordSRV;
import org.apache.commons.io.FileUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.exception.ExceptionUtils;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public class ConfigUtil {

    public static final String ARCHIVE_FOLDER_NAME = "config-archive";
    private static final String CONFIG_FILE_REGEX = "(?:config|messages|voice|linking|synchronization|alerts)\\.yml";
    private static final Pattern MIGRATION_BACKUP_PATTERN = Pattern.compile(CONFIG_FILE_REGEX + "-build\\..+\\.old(?:-\\d+)?");
    private static final Pattern LANGUAGE_BACKUP_PATTERN = Pattern.compile("(?<language>.+)\\." + CONFIG_FILE_REGEX);

    public static void migrate() {
        archiveOldBackups();

        String configVersionRaw = DiscordSRV.config().getString("ConfigVersion");
        if (configVersionRaw.contains("/")) configVersionRaw = configVersionRaw.substring(0, configVersionRaw.indexOf("/"));
        if (configVersionRaw.contains("${version}") || configVersionRaw.contains("${project.version}")) configVersionRaw = "0.0.0";

        String pluginVersionRaw = DiscordSRV.getPlugin().getDescription().getVersion();
        if (configVersionRaw.equals(pluginVersionRaw)) return;

        Version configVersion = configVersionRaw.split("\\.").length == 3
                ? Version.valueOf(configVersionRaw.replace("-SNAPSHOT", ""))
                : Version.valueOf("1." + configVersionRaw.replace("-SNAPSHOT", ""));
        Version pluginVersion = Version.valueOf(pluginVersionRaw.replace("-SNAPSHOT", ""));

        if (configVersion.equals(pluginVersion)) return; // no migration necessary
        if (configVersion.greaterThan(pluginVersion)) {
            DiscordSRV.warning("You're attempting to use a higher config version than the plugin. Things probably won't work correctly.");
            return;
        }

        String oldVersionName = configVersion.getMajorVersion() == 0 ? "invalidversion" : configVersion.toString();
        DiscordSRV.info("Your DiscordSRV config file was outdated; attempting migration...");

        try {
            Provider configProvider = DiscordSRV.config().getProvider("config");
            Provider messageProvider = DiscordSRV.config().getProvider("messages");
            Provider voiceProvider = DiscordSRV.config().getProvider("voice");
            Provider linkingProvider = DiscordSRV.config().getProvider("linking");
            Provider synchronizationProvider = DiscordSRV.config().getProvider("synchronization");
            Provider alertsProvider = DiscordSRV.config().getProvider("alerts");

            migrate("config.yml-build." + oldVersionName + ".old", DiscordSRV.getPlugin().getConfigFile(), configProvider);
            migrate("messages.yml-build." + oldVersionName + ".old", DiscordSRV.getPlugin().getMessagesFile(), messageProvider);
            migrate("voice.yml-build." + oldVersionName + ".old", DiscordSRV.getPlugin().getVoiceFile(), voiceProvider);
            migrate("linking.yml-build." + oldVersionName + ".old", DiscordSRV.getPlugin().getLinkingFile(), linkingProvider);
            migrate("synchronization.yml-build." + oldVersionName + ".old", DiscordSRV.getPlugin().getSynchronizationFile(), synchronizationProvider);
            migrate("alerts.yml-build." + oldVersionName + ".old", DiscordSRV.getPlugin().getAlertsFile(), alertsProvider);
            DiscordSRV.info("Successfully migrated configuration files to version " + pluginVersionRaw + ", the old files were moved to " + ARCHIVE_FOLDER_NAME);
        } catch (Exception e) {
            DiscordSRV.error("Failed migrating configs: " + e.getMessage());
            DiscordSRV.debug(ExceptionUtils.getStackTrace(e));
        }
    }

    /**
     * Moves a config file that is no longer in use to the config archive folder, so it doesn't clutter the plugin folder.
     *
     * @param file the file to move
     * @param archivedName the name to give the file in the archive, a timestamp is appended if it is already taken
     * @return the archived file
     */
    public static File archive(File file, String archivedName) throws IOException {
        return archive(file, new File(DiscordSRV.getPlugin().getDataFolder(), ARCHIVE_FOLDER_NAME), archivedName);
    }

    static File archive(File file, File archiveFolder, String archivedName) throws IOException {
        FileUtils.forceMkdir(archiveFolder);
        File target = new File(archiveFolder, archivedName);
        if (target.exists()) target = new File(archiveFolder, archivedName + "-" + System.currentTimeMillis());
        FileUtils.moveFile(file, target);
        return target;
    }

    /**
     * Archives backups that earlier versions left in the plugin folder.
     */
    private static void archiveOldBackups() {
        File[] backups = DiscordSRV.getPlugin().getDataFolder().listFiles(file -> file.isFile() && isBackup(file.getName()));
        if (backups == null) return;

        int moved = 0;
        for (File backup : backups) {
            try {
                archive(backup, backup.getName());
                moved++;
            } catch (IOException e) {
                DiscordSRV.warning("Failed to move " + backup.getName() + " to " + ARCHIVE_FOLDER_NAME + ": " + e.getMessage());
            }
        }
        if (moved > 0) DiscordSRV.info("Moved " + moved + " old config file" + (moved == 1 ? "" : "s") + " to " + ARCHIVE_FOLDER_NAME);
    }

    /**
     * @return whether the file name is one given to backups by config migration (config.yml-build.1.30.0.old)
     * or by the language command (English.config.yml)
     */
    static boolean isBackup(String fileName) {
        if (MIGRATION_BACKUP_PATTERN.matcher(fileName).matches()) return true;

        Matcher matcher = LANGUAGE_BACKUP_PATTERN.matcher(fileName);
        return matcher.matches() && Arrays.stream(Language.values())
                .anyMatch(language -> language.getName().equalsIgnoreCase(matcher.group("language")));
    }

    /**
     * @return the options in the given lines of a config file, with their values exactly as they are written in the file
     */
    static Map<String, String> readOptions(List<String> configLines) {
        Map<String, String> options = new HashMap<>();

        String option = null;
        StringBuilder optionValue = null;
        StringBuilder buffer = new StringBuilder();
        for (String line : configLines) {
            boolean blank = StringUtils.isBlank(line);
            if (line.startsWith("#") || (blank && option == null)) continue;
            if (blank || line.startsWith("}")) {
                if (optionValue != null) {
                    optionValue.append(line);
                    buffer.append('\n');
                }
                continue;
            }

            // values can continue without indentation: list items, closing brackets and the entries between brackets
            String[] lineSplit = line.split(":", 2);
            if (lineSplit.length != 2 || !Character.isLetterOrDigit(line.charAt(0))) {
                if (optionValue != null) {
                    optionValue.append(buffer).append('\n').append(line);
                    buffer.setLength(0);
                }
                continue;
            }

            if (option != null) {
                options.put(option, optionValue.toString());
                option = null;
                buffer.setLength(0);
            }
            String key = lineSplit[0].trim();
            if (key.equals("ConfigVersion")) continue;
            option = key;
            String value = lineSplit[1].trim();
            if (option.equals("AvatarUrl") && value.contains("https://crafatar.com")) {
                DiscordSRV.warning("AvatarUrl config option contained \"https://crafatar.com\"; Crafatar no longer allows queries from Discord so the new default provider will be used instead.");
                value = "\"\"";
            } else if (option.equals("ProxyHost") && value.equals("\"https://example.com\"")) {
                value = "\"example.com\"";
            }
            optionValue = new StringBuilder(value);
        }
        if (optionValue != null) options.put(option, optionValue.toString());
        return options;
    }

    private static void migrate(String fromFileName, File to, Provider provider) throws IOException, ParseException {
        File from = archive(to, fromFileName);
        provider.saveDefaults();

        List<String> oldConfigLines = Arrays.stream(FileUtils.readFileToString(from, StandardCharsets.UTF_8).split(System.lineSeparator() + "|\n")).collect(Collectors.toList());
        List<String> newConfigLines = Arrays.stream(FileUtils.readFileToString(to, StandardCharsets.UTF_8).split(System.lineSeparator() + "|\n")).collect(Collectors.toList());

        Map<String, String> options = readOptions(oldConfigLines);
        String option = null;
        StringBuilder newConfig = new StringBuilder();

        boolean sameOption = false;
        StringBuilder comments = new StringBuilder();
        for (String line : newConfigLines) {
            if (StringUtils.isBlank(line) || line.startsWith("#")) {
                comments.append(line).append('\n');
                continue;
            }

            if (sameOption) {
                if (StringUtils.isBlank(line.substring(0, 1))) {
                    continue;
                } else {
                    newConfig.append(option).append(": ").append(options.get(option)).append('\n').append(comments);
                    comments.setLength(0);
                    sameOption = false;
                }
            }
            String[] lineSplit = line.split(":", 2);
            if (lineSplit.length != 2) continue;
            newConfig.append(comments);
            comments.setLength(0);
            String key = lineSplit[0];
            if (!options.containsKey(key)) {
                newConfig.append(line).append('\n');
                continue;
            }
            option = key;
            DiscordSRV.debug("Migrating config option " + option + " with value " + (DebugUtil.SENSITIVE_OPTIONS.stream().anyMatch(option::equalsIgnoreCase) ? "OMITTED" : options.get(option)) + " to new config");
            sameOption = true;
        }
        if (option != null) newConfig.append(option).append(": ").append(options.get(option));
        newConfig.append(comments);

        FileUtils.writeStringToFile(to, newConfig.toString(), StandardCharsets.UTF_8);

        provider.load();
    }

    public static void logMissingOptions() {
        for (Map.Entry<Source, Provider> entry : DiscordSRV.config().getSources().entrySet()) {
            Set<String> keys;
            try {
                keys = getAllKeys(entry.getValue().getDefaults().asMap());
                keys.removeAll(getAllKeys(entry.getValue().getValues().asMap()));
            } catch (Throwable t) {
                DiscordSRV.error("Failed to check " + entry.getKey().getResourceName() + " for missing options, is it broken?", t);
                continue;
            }

            for (String missing : keys) {
                // ignore map entries
                if (missing.contains(".")) continue;

                DiscordSRV.warning("Config key " + missing + " is missing from the " + entry.getKey().getResourceName() + ".yml. Using the default value of " + entry.getValue().getDefaults().dget(missing).asObject());
            }
        }
    }

    public static Set<String> getAllKeys(Map<String, Object> map) {
        return getAllKeys(map, null);
    }
    public static Set<String> getAllKeys(Map<String, Object> map, String prefix) {
        Set<String> keys = new HashSet<>();
        for (Map.Entry<String, Object> entry : map.entrySet()) {
            String key = (prefix != null ? prefix + "." : "") + entry.getKey();
            keys.add(key);

            if (entry.getValue() instanceof Map) keys.addAll(getAllKeys((Map) entry.getValue(), key));
        }
        return keys;
    }

}
