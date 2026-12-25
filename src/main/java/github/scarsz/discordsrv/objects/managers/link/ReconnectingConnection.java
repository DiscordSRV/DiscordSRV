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

import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Holds a database connection, replacing it with a new one when it has been lost.
 */
class ReconnectingConnection {

    /**
     * How long a connection is trusted after it was last checked, so that not every query needs an extra round trip.
     */
    private static final long VALIDATION_INTERVAL = TimeUnit.SECONDS.toNanos(5);
    private static final int VALIDATION_TIMEOUT_SECONDS = 5;
    /**
     * Minimum time between connection attempts, so callers don't all have to wait for their own attempt to time out.
     */
    private static final long RETRY_INTERVAL = TimeUnit.SECONDS.toNanos(5);

    private final Connector connector;
    private final BooleanSupplier tickThread;
    private final Consumer<String> info;
    private final Consumer<String> warning;

    private final Object reconnectLock = new Object();
    private volatile Connection connection; // null until connected for the first time
    private volatile long lastValidated;
    // guarded by reconnectLock
    private boolean lost;
    private long lastAttempt;
    private String lastProblem;

    /**
     * @param tickThread whether the current thread is one that must not be blocked by reconnecting
     * @throws SQLException if the initial connection fails for another reason than the database being unreachable
     */
    ReconnectingConnection(Connector connector, BooleanSupplier tickThread, Consumer<String> info, Consumer<String> warning) throws SQLException {
        this.connector = connector;
        this.tickThread = tickThread;
        this.info = info;
        this.warning = warning;
        try {
            this.connection = connector.connect();
            this.lastValidated = nanoTime();
        } catch (SQLException e) {
            if (!isUnreachable(e)) throw e;
            this.lost = true;
            this.lastAttempt = nanoTime();
            warning.accept("Could not reach the linked accounts database, it will be used once it is available. Linked accounts are not available until then.");
        }
    }

    /**
     * @return whether the database couldn't be reached, as opposed to it refusing the connection (e.g. wrong password)
     */
    static boolean isUnreachable(Throwable throwable) {
        // the drivers use the same exceptions & SQL states for both, only the cause is different
        for (int depth = 0; throwable != null && depth < 10; depth++, throwable = throwable.getCause()) {
            if (throwable instanceof IOException) return true;
        }
        return false;
    }

    /**
     * @return a working connection, which may be a different one than before
     * @throws UnavailableException if there is no connection to the database at the moment
     */
    Connection get() throws SQLException {
        Connection current = connection;
        if (tickThread.getAsBoolean()) {
            // never wait for the database to come back here, one of the other threads will reconnect
            if (current == null || current.isClosed()) throw new UnavailableException(null);
            return current;
        }
        if (isUsable(current)) return current;

        synchronized (reconnectLock) {
            // another thread might have reconnected while this one was waiting
            if (connection != current && isUsable(connection)) return connection;

            if (lost && nanoTime() - lastAttempt < RETRY_INTERVAL) throw new UnavailableException(null);
            if (!lost) {
                lost = true;
                warning.accept("Lost connection to the linked accounts database, reconnecting. Linked accounts might not be available until then.");
            }

            if (connection != null) {
                try {
                    connection.close();
                } catch (SQLException ignored) {}
            }

            try {
                connection = connector.connect();
            } catch (SQLException | RuntimeException e) {
                String problem = isUnreachable(e) ? null : String.valueOf(e.getMessage());
                if (problem != null && !problem.equals(lastProblem)) warning.accept("Could not connect to the linked accounts database: " + problem);
                lastProblem = problem;
                throw new UnavailableException(e);
            } finally {
                lastAttempt = nanoTime();
            }
            lastValidated = nanoTime();
            lost = false;
            lastProblem = null;
            info.accept("Connected to the linked accounts database");
            return connection;
        }
    }

    private boolean isUsable(Connection connection) throws SQLException {
        if (connection == null || connection.isClosed()) return false;
        if (nanoTime() - lastValidated < VALIDATION_INTERVAL) return true;
        if (!connection.isValid(VALIDATION_TIMEOUT_SECONDS)) return false;
        lastValidated = nanoTime();
        return true;
    }

    // overridden in tests
    long nanoTime() {
        return System.nanoTime();
    }

    interface Connector {
        Connection connect() throws SQLException;
    }

    /**
     * Thrown when there is no connection to the database, which has already been logged once at that point.
     */
    static class UnavailableException extends SQLException {
        UnavailableException(Throwable cause) {
            super("Not connected to the linked accounts database", cause);
        }
    }

}
