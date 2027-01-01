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

import github.scarsz.discordsrv.Debug;
import github.scarsz.discordsrv.DiscordSRV;
import github.scarsz.discordsrv.objects.ExpiringDualHashBidiMap;
import github.scarsz.discordsrv.objects.managers.link.file.AppendOnlyFileAccountLinkManager;
import github.scarsz.discordsrv.util.*;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.exception.ExceptionUtils;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.player.PlayerLoginEvent;
import org.bukkit.event.player.PlayerQuitEvent;

import java.io.File;
import java.io.IOException;
import java.sql.*;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@SuppressWarnings("SqlResolve")
public class JdbcAccountLinkManager extends AbstractAccountLinkManager {

    // https://regex101.com/r/EuPRjG
    private final static Pattern JDBC_PATTERN = Pattern.compile("^(?<proto>\\w+):(?<engine>\\w+)://(?<host>.+?)(:(?<port>\\d{1,5}|PORT))?/(?<name>\\w+)\\??(?<params>.+)$");
    private final static long EXPIRY_TIME_ONLINE = TimeUnit.MINUTES.toMillis(3);

    private final ReconnectingConnection connection;
    private final String accountsTable;
    private final String codesTable;

    private final ExpiringDualHashBidiMap<UUID, String> cache = new ExpiringDualHashBidiMap<>(TimeUnit.SECONDS.toMillis(10));
    private int count;
    private volatile boolean tablesPrepared;
    private final AtomicBoolean migrationPending = new AtomicBoolean();

    private void putExpiring(UUID uuid, String discordId, long expiryTime) {
        synchronized (cache) {
            cache.putExpiring(uuid, discordId, expiryTime);
        }
    }

    public static boolean shouldUseJdbc() {
        return shouldUseJdbc(false);
    }

    public static boolean shouldUseJdbc(boolean quiet) {
        String jdbc = DiscordSRV.config().getString("Experiment_JdbcAccountLinkBackend");
        if (StringUtils.isBlank(jdbc)) return false;

        try {
            Matcher matcher = JDBC_PATTERN.matcher(jdbc);

            if (!matcher.matches()) {
                if (!quiet) DiscordSRV.error("Not using JDBC because the JDBC connection string is invalid!");
                return false;
            }

            if (!matcher.group("proto").equalsIgnoreCase("jdbc")) {
                if (!quiet) DiscordSRV.error("Not using JDBC because the protocol of the JDBC URL is wrong!");
                return false;
            }

            String engine = matcher.group("engine");
            String host = matcher.group("host");
            String port = matcher.group("port");
            String database = matcher.group("name");

            if (!engine.equalsIgnoreCase("mysql")) {
                if (!quiet) DiscordSRV.error("Only MySQL is supported for JDBC currently, not using JDBC");
                return false;
            }

            if (host.equalsIgnoreCase("host") ||
                port.equalsIgnoreCase("port") ||
                database.equalsIgnoreCase("database")) {
                if (!quiet) DiscordSRV.debug(Debug.ACCOUNT_LINKING, "Not using JDBC, one of host/port/database was default");
                return false;
            }

            return true;
        } catch (Exception e) {
            if (!quiet) DiscordSRV.error("Not using JDBC because of exception while matching parts of JDBC url: " + e.getMessage() + "\n" + ExceptionUtils.getStackTrace(e));
            return false;
        }
    }

    public JdbcAccountLinkManager() throws SQLException {
        String jdbc = DiscordSRV.config().getString("Experiment_JdbcAccountLinkBackend");
        if (!shouldUseJdbc(true) || StringUtils.isBlank(jdbc)) throw new RuntimeException("JDBC is not wanted");

        String jdbcUsername = DiscordSRV.config().getString("Experiment_JdbcUsername");
        String jdbcPassword = DiscordSRV.config().getString("Experiment_JdbcPassword");

        Properties properties = new Properties();
        if (StringUtils.isNotBlank(jdbcUsername)) properties.put("user", jdbcUsername);
        if (StringUtils.isNotBlank(jdbcPassword)) properties.put("password", jdbcPassword);

        // without this a connection attempt can block for minutes, options in the JDBC url take priority
        properties.put("connectTimeout", String.valueOf(TimeUnit.SECONDS.toMillis(10)));

        String tablePrefix = DiscordSRV.config().getString("Experiment_JdbcTablePrefix");
        if (StringUtils.isBlank(tablePrefix)) tablePrefix = ""; else tablePrefix += "_";
        accountsTable = tablePrefix + "accounts";
        codesTable = tablePrefix + "codes";

        this.connection = new ReconnectingConnection(() -> {
            Connection connection = connect(jdbc, properties);
            try {
                // done here because the database might not be reachable yet when the server starts
                prepareTables(connection);
            } catch (SQLException | RuntimeException e) {
                connection.close();
                throw e;
            }
            return connection;
        }, Bukkit::isPrimaryThread, DiscordSRV::info, message -> DiscordSRV.warning(
                StringUtils.isNotBlank(jdbcUsername) ? message.replace("'" + jdbcUsername + "'", "<jdbc username>") : message
        ));

        SchedulerUtil.runTaskTimerAsynchronously(DiscordSRV.getPlugin(), () -> {
            try {
                this.connection.get();
                if (migrationPending.getAndSet(false)) migrateFile();

                long currentTime = System.currentTimeMillis();
                for (Player onlinePlayer : Bukkit.getOnlinePlayers()) {
                    UUID uuid = onlinePlayer.getUniqueId();
                    if (!cache.containsKey(uuid) || cache.getExpiryTime(uuid) - TimeUnit.SECONDS.toMillis(30) < currentTime) {
                        putExpiring(uuid, queryDiscordId(uuid), System.currentTimeMillis() + EXPIRY_TIME_ONLINE);
                    }
                }

                try (final PreparedStatement statement = this.connection.get().prepareStatement(
                        "select COUNT(*) as accountcount from " + accountsTable + ";")) {
                    try (ResultSet resultSet = statement.executeQuery()) {
                        if (resultSet.next()) {
                            count = resultSet.getInt("accountcount");
                        }
                    }
                }
            } catch (SQLException e) {
                queryFailed(e);
            }
        }, 1L, 200L);
    }

    private void prepareTables(Connection connection) throws SQLException {
        if (tablesPrepared) return;

        if (SQLUtil.checkIfTableExists(connection, accountsTable)) {
            Map<String, String> expected = new HashMap<>();
            expected.put("discord", "varchar(32)");
            expected.put("uuid", "varchar(36)");
            if (!SQLUtil.checkIfTableMatchesStructure(connection, accountsTable, expected)) {
                throw new SQLException("JDBC table " + accountsTable + " does not match expected structure");
            }
        } else {
            try (final PreparedStatement statement = connection.prepareStatement(
                    "create table " + accountsTable + "\n" +
                            "(\n" +
                            "    link    int auto_increment primary key,\n" +
                            "    discord varchar(32) not null,\n" +
                            "    uuid    varchar(36) not null,\n" +
                            "    constraint accounts_discord_uindex unique (discord),\n" +
                            "    constraint accounts_uuid_uindex unique (uuid)\n" +
                            ");")) {
                statement.executeUpdate();
            }
        }

        if (SQLUtil.checkIfTableExists(connection, codesTable)) {
            final Map<String, String> expected = new HashMap<>();
            expected.put("code", "char(4)");
            expected.put("uuid", "varchar(36)");

            final Map<String, String> legacyExpected = new HashMap<>(expected);
            legacyExpected.put("expiration", "bigint(20)");
            expected.put("expiration", "bigint");
            if (!(SQLUtil.checkIfTableMatchesStructure(connection, codesTable, expected, false)
            || SQLUtil.checkIfTableMatchesStructure(connection, codesTable, legacyExpected))) {
                throw new SQLException("JDBC table " + codesTable + " does not match expected structure");
            }
        } else {
            try (final PreparedStatement statement = connection.prepareStatement(
                    "create table " + codesTable + "\n" +
                            "(\n" +
                            "    code       char(4)     not null primary key,\n" +
                            "    uuid       varchar(36) not null,\n" +
                            "    expiration bigint(20)  not null,\n" +
                            "    constraint codes_uuid_uindex unique (uuid)\n" +
                            ");")) {
                statement.executeUpdate();
            }
        }

        DiscordSRV.info("JDBC tables passed validation, using JDBC account backend");
        tablesPrepared = true;
    }

    private static Connection connect(String jdbc, Properties properties) throws SQLException {
        try {
            // new driver
            Class.forName("com.mysql.cj.jdbc.NonRegisteringDriver");
            return new com.mysql.cj.jdbc.NonRegisteringDriver().connect(jdbc, properties);
        } catch (ClassNotFoundException ignored) {
            // old driver
            try {
                Class<?> driverClass = Class.forName("com.mysql.jdbc.Driver");
                Object driver = driverClass.getDeclaredConstructor().newInstance();
                // We have to do this via reflection because Paper's plugin mapping loads all referenced classes...
                return (Connection) driverClass
                        .getMethod("connect", String.class, Properties.class)
                        .invoke(driver, jdbc, properties);
            } catch (ReflectiveOperationException e) {
                if (e.getCause() instanceof SQLException) throw (SQLException) e.getCause();
                throw new RuntimeException("Failed to connect with old MySQL driver", e);
            }
        }
    }

    /**
     * Logs a failed query, unless it failed because the connection is lost: that is only logged once.
     */
    private static void queryFailed(SQLException e) {
        if (e instanceof ReconnectingConnection.UnavailableException) {
            DiscordSRV.debug(Debug.ACCOUNT_LINKING, e);
        } else {
            DiscordSRV.error(e);
        }
    }

    public void migrateFile() {
        File accountsFile = new File(DiscordSRV.getPlugin().getDataFolder(), "accounts.aof");
        if (accountsFile.exists()) {
            try {
                if (accountsFile.length() != 0) {
                    // not replaced if it is lost, so the import fails instead of continuing without the transaction
                    Connection connection;
                    try {
                        connection = this.connection.get();
                    } catch (ReconnectingConnection.UnavailableException e) {
                        DiscordSRV.info("Linked accounts file will be imported once the database is available");
                        migrationPending.set(true);
                        return;
                    }

                    DiscordSRV.info("linked accounts file exists and we want to use JDBC backend, importing...");
                    Map<String, UUID> accounts = new AppendOnlyFileAccountLinkManager().getLinkedAccounts();
                    File importFile = new File(accountsFile.getParentFile(), "accounts.aof.imported");
                    if (!accountsFile.renameTo(importFile)) throw new RuntimeException("Failed to move accounts file to " + importFile.getName());
                    connection.setAutoCommit(false);
                    try {
                        for (Map.Entry<String, UUID> entry : accounts.entrySet()) {
                            String discord = entry.getKey();
                            UUID uuid = entry.getValue();

                            unlink(discord);
                            unlink(uuid);

                            try (final PreparedStatement statement = connection.prepareStatement("insert into " + accountsTable + " (discord, uuid) VALUES (?, ?)")) {
                                statement.setString(1, discord);
                                statement.setString(2, uuid.toString());
                                statement.executeUpdate();
                            }
                        }
                    } catch (SQLException | RuntimeException e) {
                        // don't leave the connection in the transaction, or nothing after this would be saved
                        if (!connection.isClosed()) {
                            connection.rollback();
                            connection.setAutoCommit(true);
                        }
                        throw e;
                    }
                    DiscordSRV.info("Imported " + accounts.size() + " accounts to JDBC, committing...");
                    connection.setAutoCommit(true); // commit all changes at once
                    DiscordSRV.info("Finished importing accounts to JDBC backend");
                } else {
                    if (!accountsFile.delete()) {
                        accountsFile.deleteOnExit();
                    }
                }
            } catch (Exception e) {
                if (e instanceof RuntimeException) {
                    DiscordSRV.error("Failed to import linked accounts file: " + e.getMessage());
                } else {
                    DiscordSRV.error("Failed to import linked accounts file", e);
                }
            }
        }
    }

    private void dropExpiredCodes() {
        try (final PreparedStatement statement = connection.get().prepareStatement("delete from " + codesTable + " where `expiration` < ?")) {
            statement.setLong(1, System.currentTimeMillis());
            statement.executeUpdate();
        } catch (SQLException e) {
            queryFailed(e);
        }
    }

    @Override
    public Map<String, UUID> getLinkingCodes() {
        ensureOffThread(false);
        dropExpiredCodes();

        Map<String, UUID> codes = new HashMap<>();

        try (final PreparedStatement statement = connection.get().prepareStatement("select * from " + codesTable)) {
            try (final ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    codes.put(result.getString("code"), UUID.fromString(result.getString("uuid")));
                }
            }
        } catch (SQLException e) {
            queryFailed(e);
        }

        return codes;
    }

    @Override
    public Map<String, UUID> getLinkedAccounts() {
        ensureOffThread(false);
        Map<String, UUID> accounts = new HashMap<>();

        try (final PreparedStatement statement = connection.get().prepareStatement("select * from " + accountsTable)) {
            try (final ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    accounts.put(result.getString("discord"), UUID.fromString(result.getString("uuid")));
                }
            }
        } catch (SQLException e) {
            queryFailed(e);
        }

        return accounts;
    }

    @Override
    public String getDiscordIdFromCache(UUID uuid) {
        return cache.get(uuid);
    }

    @Override
    public UUID getUuidFromCache(String discordId) {
        return cache.getKey(discordId);
    }

    @Override
    public String generateCode(UUID playerUuid) {
        // delete an already existing code if one exists
        if (getLinkingCodes().values().stream().anyMatch(playerUuid::equals)) {
            try (final PreparedStatement statement = connection.get().prepareStatement("delete from " + codesTable + " where `uuid` = ?")) {
                statement.setString(1, playerUuid.toString());
                statement.executeUpdate();
            } catch (SQLException e) {
                queryFailed(e);
            }
        }

        String code;
        do {
            int numbers = ThreadLocalRandom.current().nextInt(10000);
            code = String.format("%04d", numbers);
        } while (getLinkingCodes().containsKey(code));

        try (final PreparedStatement statement = connection.get().prepareStatement("insert into " + codesTable + " (`code`, `uuid`, `expiration`) VALUES (?, ?, ?)")) {
            statement.setString(1, code);
            statement.setString(2, playerUuid.toString());
            statement.setLong(3, System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(5));
            statement.executeUpdate();
        } catch (SQLException e) {
            queryFailed(e);
        }

        return code;
    }

    @Override
    public String process(String code, String discordId) {
        ensureOffThread(false);

        String mention = DiscordUtil.getUserById(discordId).getAsMention();

        UUID existingUuid = getUuid(discordId);
        boolean alreadyLinked = existingUuid != null;
        if (alreadyLinked) {
            if (DiscordSRV.config().getBoolean("MinecraftDiscordAccountLinkedAllowRelinkBySendingANewCode")) {
                unlink(discordId);
            } else {
                OfflinePlayer offlinePlayer = DiscordSRV.getPlugin().getServer().getOfflinePlayer(existingUuid);
                return LangUtil.Message.ALREADY_LINKED.toString()
                        .replace("%username%", String.valueOf(offlinePlayer.getName()))
                        .replace("%uuid%", offlinePlayer.getUniqueId().toString())
                        .replace("%mention%", mention);
            }
        }

        // strip the code to get rid of non-numeric characters
        code = code.replaceAll("[^0-9]", "");

        UUID uuid = codeGuard.findOwner(getLinkingCodes(), code, discordId);
        if (uuid != null) {
            link(discordId, uuid);

            try (final PreparedStatement statement = connection.get().prepareStatement("delete from " + codesTable + " where `code` = ?")) {
                statement.setString(1, code);
                statement.executeUpdate();
            } catch (SQLException e) {
                queryFailed(e);
            }

            OfflinePlayer player = Bukkit.getOfflinePlayer(uuid);
            if (player.isOnline()) {
                MessageUtil.sendMessage(player.getPlayer(), LangUtil.Message.MINECRAFT_ACCOUNT_LINKED.toString()
                        .replace("%username%", DiscordUtil.getUserById(discordId).getName())
                        .replace("%id%", DiscordUtil.getUserById(discordId).getId())
                );
            }

            return LangUtil.Message.DISCORD_ACCOUNT_LINKED.toString()
                    .replace("%name%", PrettyUtil.beautifyUsername(player, "<Unknown>", false))
                    .replace("%displayname%", PrettyUtil.beautifyNickname(player, "<Unknown>", false))
                    .replace("%uuid%", uuid.toString())
                    .replace("%mention%", mention);
        }

        String reply = code.length() == 4
                ? LangUtil.Message.UNKNOWN_CODE.toString()
                : LangUtil.Message.INVALID_CODE.toString();
        return reply
                .replace("%code%", code)
                .replace("%mention%", mention);
    }

    @Override
    public String getDiscordId(UUID uuid) {
        synchronized (cache) {
            if (cache.containsKey(uuid)) return cache.get(uuid);
        }
        ensureOffThread(true);
        String discordId;
        try {
            discordId = queryDiscordId(uuid);
        } catch (SQLException e) {
            queryFailed(e);
            return null; // unknown, don't cache them as not linked
        }
        synchronized (cache) {
            cache.put(uuid, discordId);
        }
        return discordId;
    }

    @Override
    public String getDiscordIdBypassCache(UUID uuid) {
        try {
            return queryDiscordId(uuid);
        } catch (SQLException e) {
            queryFailed(e);
            return null;
        }
    }

    @Override
    public String lookupDiscordId(UUID uuid) throws IOException {
        try {
            return queryDiscordId(uuid);
        } catch (SQLException e) {
            throw new IOException("Failed to look up the linked account of " + uuid, e);
        }
    }

    private String queryDiscordId(UUID uuid) throws SQLException {
        try (final PreparedStatement statement = connection.get().prepareStatement("select discord from " + accountsTable + " where uuid = ?")) {
            statement.setString(1, uuid.toString());
            try (final ResultSet result = statement.executeQuery()) {
                return result.next() ? result.getString("discord") : null;
            }
        }
    }

    @Override
    public Map<UUID, String> getManyDiscordIds(Set<UUID> uuids) {
        ensureOffThread(false);
        Map<UUID, String> results = new HashMap<>();

        try {
            Array uuidArray = connection.get().createArrayOf("varchar", uuids.toArray(new UUID[0]));
            try (final PreparedStatement statement = connection.get().prepareStatement("select uuid, discord from " + accountsTable + " where uuid in (?)")) {
                statement.setArray(1, uuidArray);
                try (final ResultSet result = statement.executeQuery()) {
                    while (result.next()) {
                        UUID uuid = UUID.fromString(result.getString("uuid"));
                        String discordId = result.getString("discord");
                        results.put(uuid, discordId);
                    }
                }
            } catch (SQLException e) {
                queryFailed(e);
            }
        } catch (SQLFeatureNotSupportedException e) {
            try {
                for (UUID uuid : uuids) {
                    try (final PreparedStatement statement = connection.get().prepareStatement("select discord from " + accountsTable + " where uuid = ?")) {
                        statement.setString(1, uuid.toString());
                        try (final ResultSet result = statement.executeQuery()) {
                            while (result.next()) {
                                String discordId = result.getString("discord");
                                results.put(uuid, discordId);
                            }
                        }
                    }
                }
            } catch (SQLException e2) {
                queryFailed(e2);
            }
        } catch (SQLException e) {
            queryFailed(e);
        }

        return results;
    }

    @Override
    public UUID getUuid(String discordId) {
        synchronized (cache) {
            if (cache.containsValue(discordId)) return cache.getKey(discordId);
        }
        ensureOffThread(true);
        UUID uuid;
        try {
            uuid = queryUuid(discordId);
        } catch (SQLException e) {
            queryFailed(e);
            return null; // unknown, don't cache them as not linked
        }
        synchronized (cache) {
            cache.put(uuid, discordId);
        }
        return uuid;
    }

    @Override
    public int getLinkedAccountCount() {
        return count;
    }

    @Override
    public UUID getUuidBypassCache(String discordId) {
        try {
            return queryUuid(discordId);
        } catch (SQLException e) {
            queryFailed(e);
            return null;
        }
    }

    private UUID queryUuid(String discordId) throws SQLException {
        try (final PreparedStatement statement = connection.get().prepareStatement("select uuid from " + accountsTable + " where discord = ?")) {
            statement.setString(1, discordId);
            try (final ResultSet result = statement.executeQuery()) {
                return result.next() ? UUID.fromString(result.getString("uuid")) : null;
            }
        }
    }

    @Override
    public boolean isInCache(UUID uuid) {
        return cache.containsKey(uuid);
    }

    @Override
    public boolean isInCache(String discordId) {
        return cache.containsValue(discordId);
    }

    @Override
    public Map<String, UUID> getManyUuids(Set<String> discordIds) {
        ensureOffThread(false);
        Map<String, UUID> results = new HashMap<>();

        try {
            Array discordIdArray = connection.get().createArrayOf("varchar", discordIds.toArray(new String[0]));
            try (final PreparedStatement statement = connection.get().prepareStatement("select discord, uuid from " + accountsTable + " where discord in (?)")) {
                statement.setArray(1, discordIdArray);
                try (final ResultSet result = statement.executeQuery()) {
                    while (result.next()) {
                        String discordId = result.getString("discord");
                        UUID uuid = UUID.fromString(result.getString("uuid"));
                        results.put(discordId, uuid);
                    }
                }
            } catch (SQLException e) {
                queryFailed(e);
            }
        } catch (SQLFeatureNotSupportedException e) {
            for (String discordId : discordIds) {
                try (final PreparedStatement statement = connection.get().prepareStatement("select uuid from " + accountsTable + " where discord = ?")) {
                    statement.setString(1, discordId);
                    try (final ResultSet result = statement.executeQuery()) {
                        while (result.next()) {
                            UUID uuid = UUID.fromString(result.getString("uuid"));
                            results.put(discordId, uuid);
                        }
                    }
                } catch (SQLException e2) {
                    queryFailed(e2);
                }
            }
        } catch (SQLException e) {
            queryFailed(e);
        }

        return results;
    }

    @Override
    public void link(String discordId, UUID uuid) {
        if (discordId.trim().isEmpty()) {
            throw new IllegalArgumentException("Empty discord id's are not allowed");
        }
        ensureOffThread(false);
        DiscordSRV.debug(Debug.ACCOUNT_LINKING, "JDBC Account link: " + discordId + ": " + uuid);

        // make sure the user isn't linked
        unlink(discordId);
        unlink(uuid);

        try (final PreparedStatement statement = connection.get().prepareStatement("insert into " + accountsTable + " (discord, uuid) VALUES (?, ?)")) {
            statement.setString(1, discordId);
            statement.setString(2, uuid.toString());
            statement.executeUpdate();

            // put in cache so after link procedures will for sure have the links available
            cache.put(uuid, discordId);
            afterLink(discordId, uuid);
        } catch (SQLException e) {
            queryFailed(e);
        }
    }

    @Override
    public void unlink(UUID uuid) {
        ensureOffThread(false);
        String discord = getDiscordId(uuid);
        if (discord == null) return;

        beforeUnlink(uuid, discord);
        try (final PreparedStatement statement = connection.get().prepareStatement("delete from " + accountsTable + " where `uuid` = ?")) {
            statement.setString(1, uuid.toString());
            statement.executeUpdate();
        } catch (SQLException e) {
            queryFailed(e);
        }
        cache.remove(uuid);
        afterUnlink(uuid, discord);
    }

    @Override
    public void unlink(String discordId) {
        ensureOffThread(false);
        UUID uuid = getUuid(discordId);
        if (uuid == null) return;

        beforeUnlink(uuid, discordId);
        try (final PreparedStatement statement = connection.get().prepareStatement("delete from " + accountsTable + " where `discord` = ?")) {
            statement.setString(1, discordId);
            statement.executeUpdate();
        } catch (SQLException e) {
            queryFailed(e);
        }
        cache.removeValue(discordId);
        afterUnlink(uuid, discordId);
    }

    @Override
    public void save() {
        try {
            Connection connection = this.connection.get();
            if (!connection.getAutoCommit()) {
                connection.commit();
            }
        } catch (SQLException e) {
            queryFailed(e);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerLogin(PlayerLoginEvent event) {
        SchedulerUtil.runTaskAsynchronously(DiscordSRV.getPlugin(), () -> {
            UUID uuid = event.getPlayer().getUniqueId();
            try {
                putExpiring(uuid, queryDiscordId(uuid), System.currentTimeMillis() + EXPIRY_TIME_ONLINE);
            } catch (SQLException e) {
                queryFailed(e);
            }
        });
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerQuit(PlayerQuitEvent event) {
        UUID uuid = event.getPlayer().getUniqueId();
        if (!cache.containsKey(uuid)) return;
        long expiryTime = cache.getExpiryTime(uuid);
        long currentTime = System.currentTimeMillis();
        long expiryDelay = cache.getExpiryDelay();
        if (expiryTime - currentTime > expiryDelay) cache.setExpiryTime(uuid, currentTime + expiryDelay);
    }

}
