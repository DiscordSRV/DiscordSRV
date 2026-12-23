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

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.net.ConnectException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

public class ReconnectingConnectionTest {

    private static long now;

    private final List<FakeConnection> connections = new ArrayList<>();
    private final List<String> infos = new ArrayList<>();
    private final List<String> warnings = new ArrayList<>();
    private boolean databaseUp = true;
    private SQLException failure = new SQLException("link failure", new RuntimeException(new ConnectException("refused")));
    private boolean tickThread = false;
    private int attempts = 0;
    private ReconnectingConnection connection;

    @BeforeEach
    public void connect() throws SQLException {
        connection = new ReconnectingConnection(() -> {
            attempts++;
            if (!databaseUp) throw failure;
            FakeConnection fake = new FakeConnection();
            connections.add(fake);
            return fake.proxy;
        }, () -> tickThread, infos::add, warnings::add) {
            @Override
            long nanoTime() {
                return now;
            }
        };
    }

    @Test
    public void keepsWorkingConnection() throws SQLException {
        Connection first = connection.get();
        pass(60);
        assertSame(first, connection.get());
        assertEquals(1, attempts);
        assertTrue(warnings.isEmpty());
    }

    @Test
    public void onlyValidatesOccasionally() throws SQLException {
        for (int i = 0; i < 10; i++) connection.get();
        assertEquals(0, connections.get(0).validations);
        pass(6);
        for (int i = 0; i < 10; i++) connection.get();
        assertEquals(1, connections.get(0).validations);
    }

    @Test
    public void replacesClosedConnection() throws SQLException {
        Connection first = connection.get();
        connections.get(0).closed = true;
        assertNotSame(first, connection.get());
    }

    @Test
    public void replacesAndClosesBrokenConnection() throws SQLException {
        Connection first = connection.get();
        connections.get(0).valid = false;
        pass(6);
        assertNotSame(first, connection.get());
        assertTrue(connections.get(0).closed);
        assertEquals(1, warnings.size());
        assertEquals(1, infos.size());
    }

    @Test
    public void limitsAttemptsAndWarnsOnceWhileDown() throws SQLException {
        connections.get(0).closed = true;
        databaseUp = false;
        for (int i = 0; i < 10; i++) assertUnavailable();
        assertEquals(2, attempts);
        pass(6);
        assertUnavailable();
        assertEquals(3, attempts);
        assertEquals(1, warnings.size());

        databaseUp = true;
        assertUnavailable(); // too soon after the previous attempt
        pass(6);
        assertFalse(connection.get().isClosed());
        assertEquals(1, infos.size());

        // losing it again is reported again
        connections.get(1).closed = true;
        connection.get();
        assertEquals(2, warnings.size());
    }

    @Test
    public void neverReconnectsOnTickThread() throws SQLException {
        connections.get(0).closed = true;
        tickThread = true;
        assertUnavailable();
        assertEquals(1, attempts);
        tickThread = false;
        connection.get();
        tickThread = true;
        assertFalse(connection.get().isClosed());
    }

    @Test
    public void connectsLaterIfUnreachableAtFirst() throws SQLException {
        databaseUp = false;
        connect();
        assertEquals(1, warnings.size());
        assertUnavailable();
        tickThread = true;
        assertUnavailable();
        tickThread = false;

        databaseUp = true;
        pass(6);
        assertFalse(connection.get().isClosed());
        assertEquals(1, warnings.size());
        assertEquals(1, infos.size());
    }

    @Test
    public void failsIfRefusedAtFirst() {
        databaseUp = false;
        failure = new SQLException("Access denied", new RuntimeException("Access denied"));
        assertThrows(SQLException.class, this::connect);
    }

    @Test
    public void reportsRefusalOnce() throws SQLException {
        connections.get(0).closed = true;
        databaseUp = false;
        failure = new SQLException("Access denied");
        for (int i = 0; i < 3; i++) {
            assertUnavailable();
            pass(6);
        }
        assertEquals(2, warnings.size()); // lost connection + reason
        assertTrue(warnings.get(1).contains("Access denied"));
    }

    private void assertUnavailable() {
        assertThrows(ReconnectingConnection.UnavailableException.class, () -> connection.get());
    }

    private static void pass(int seconds) {
        now += TimeUnit.SECONDS.toNanos(seconds);
    }

    private static class FakeConnection {
        private boolean closed = false;
        private boolean valid = true;
        private int validations = 0;
        private final Connection proxy = (Connection) Proxy.newProxyInstance(getClass().getClassLoader(), new Class[]{Connection.class}, (proxy, method, args) -> {
            switch (method.getName()) {
                case "isClosed": return closed;
                case "isValid": validations++; return valid && !closed;
                case "close": closed = true; return null;
                default: throw new UnsupportedOperationException(method.getName());
            }
        });
    }

}
