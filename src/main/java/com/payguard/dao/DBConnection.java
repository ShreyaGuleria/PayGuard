/**
 * Module: com.payguard.dao.DBConnection
 * Purpose: Opens SQLite connections and creates PayGuard's database tables.
 * Module lead (reviews and explains this module): Hitakshi
 * Viva focus: SQLite connections and schema setup
 * Concepts used: JDBC, SQLite, PreparedStatement
 */
package com.payguard.dao;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import org.sqlite.SQLiteConfig;

/** Centralizes database setup so all DAOs use the same SQLite file. */
public class DBConnection {
    private static String databaseUrl() {
        return "jdbc:sqlite:" + System.getProperty("payguard.db.path", "payguard.db");
    }

    /** Opens a connection to the local PayGuard database file. */
    public static Connection getConnection() throws SQLException {
        return DriverManager.getConnection(databaseUrl());
    }

    /** Acquires SQLite's write reservation before reading balances for a multi-step write. */
    static Connection getWriteConnection() throws SQLException {
        SQLiteConfig config = new SQLiteConfig();
        config.setTransactionMode(SQLiteConfig.TransactionMode.IMMEDIATE);
        return DriverManager.getConnection(databaseUrl(), config.toProperties());
    }

    /** Creates the tables when the application starts, leaving existing data intact. */
    public static void initializeDatabase() throws SQLException {
        try (Connection connection = getWriteConnection()) {
            connection.setAutoCommit(false);
            try (PreparedStatement accountTable = connection.prepareStatement(
                    "CREATE TABLE IF NOT EXISTS accounts ("
                            + "id INTEGER PRIMARY KEY AUTOINCREMENT, "
                            + "holder_name TEXT NOT NULL, "
                            + "balance TEXT NOT NULL)")) {
                accountTable.executeUpdate();
            }

            try (PreparedStatement transactionTable = connection.prepareStatement(
                    "CREATE TABLE IF NOT EXISTS transactions ("
                            + "id INTEGER PRIMARY KEY AUTOINCREMENT, "
                            + "sender_account_id INTEGER NOT NULL, "
                            + "receiver_account_id INTEGER NOT NULL, "
                            + "amount TEXT NOT NULL, "
                            + "timestamp TEXT NOT NULL, "
                            + "status TEXT NOT NULL, "
                            + "FOREIGN KEY(sender_account_id) REFERENCES accounts(id), "
                            + "FOREIGN KEY(receiver_account_id) REFERENCES accounts(id))")) {
                transactionTable.executeUpdate();
            }

            addColumnIfMissing(connection, "accounts", "closed", "INTEGER NOT NULL DEFAULT 0");
            addColumnIfMissing(connection, "transactions", "refund_of",
                    "INTEGER REFERENCES transactions(id)");
            try (PreparedStatement index = connection.prepareStatement(
                    "CREATE UNIQUE INDEX IF NOT EXISTS one_refund_per_payment ON transactions(refund_of)")) {
                index.executeUpdate();
            }
            connection.setAutoCommit(true);
        }
    }

    /** Upgrades databases created by earlier versions using fixed schema identifiers. */
    private static void addColumnIfMissing(Connection connection, String table, String column,
                                           String definition) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("PRAGMA table_info(" + table + ")");
             ResultSet columns = statement.executeQuery()) {
            while (columns.next()) {
                if (column.equals(columns.getString("name"))) {
                    return;
                }
            }
        }
        try (PreparedStatement statement = connection.prepareStatement(
                "ALTER TABLE " + table + " ADD COLUMN " + column + " " + definition)) {
            statement.executeUpdate();
        }
    }
}
