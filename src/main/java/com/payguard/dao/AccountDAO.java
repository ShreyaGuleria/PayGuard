/**
 * Module: com.payguard.dao.AccountDAO
 * Purpose: Saves, finds, updates, and deletes account records with JDBC.
 * Module lead (reviews and explains this module): Hitakshi
 * Viva focus: JDBC CRUD for accounts
 * Concepts used: JDBC, CRUD, PreparedStatement
 */
package com.payguard.dao;

import com.payguard.model.Account;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/** Performs account CRUD operations without putting SQL in the menu code. */
public class AccountDAO implements Repository<Account> {

    /** Inserts an account and returns its generated database ID. */
    @Override
    public long create(Account account) throws SQLException {
        String sql = "INSERT INTO accounts (holder_name, balance) VALUES (?, ?)";
        try (Connection connection = DBConnection.getConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, account.getHolderName());
            statement.setString(2, account.getBalance().toPlainString());
            statement.executeUpdate();
            // SQLite keeps this value per connection, so read it before closing this connection.
            try (PreparedStatement idStatement = connection.prepareStatement("SELECT last_insert_rowid()");
                 ResultSet results = idStatement.executeQuery()) {
                long id = results.getLong(1);
                account.setId(id);
                return id;
            }
        }
    }

    /** Finds one account by ID and returns null when no matching row exists. */
    @Override
    public Account findById(long id) throws SQLException {
        try (Connection connection = DBConnection.getConnection()) {
            return findById(connection, id);
        }
    }

    static Account findById(Connection connection, long id) throws SQLException {
        String sql = "SELECT id, holder_name, balance, closed FROM accounts WHERE id = ?";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setLong(1, id);
            try (ResultSet results = statement.executeQuery()) {
                if (results.next()) {
                    return readAccount(results);
                }
            }
        }
        return null;
    }

    /** Returns all accounts in ID order for display and CSV export. */
    @Override
    public List<Account> findAll() throws SQLException {
        List<Account> accounts = new ArrayList<>();
        String sql = "SELECT id, holder_name, balance, closed FROM accounts ORDER BY id";
        try (Connection connection = DBConnection.getConnection();
             PreparedStatement statement = connection.prepareStatement(sql);
             ResultSet results = statement.executeQuery()) {
            while (results.next()) {
                accounts.add(readAccount(results));
            }
        }
        return accounts;
    }

    /** Updates the name and balance of an open account. */
    @Override
    public boolean update(Account account) throws SQLException {
        String sql = "UPDATE accounts SET holder_name = ?, balance = ? WHERE id = ? AND closed = 0";
        try (Connection connection = DBConnection.getConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, account.getHolderName());
            statement.setString(2, account.getBalance().toPlainString());
            statement.setLong(3, account.getId());
            return statement.executeUpdate() > 0;
        }
    }

    /** Changes the name without writing back a potentially stale balance. */
    public boolean rename(long id, String holderName) throws SQLException {
        String sql = "UPDATE accounts SET holder_name = ? WHERE id = ?";
        try (Connection connection = DBConnection.getConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, holderName);
            statement.setLong(2, id);
            return statement.executeUpdate() == 1;
        }
    }

    /** Closes a zero-balance account while retaining the account and its history. */
    public void close(long id) throws SQLException {
        try (Connection connection = DBConnection.getWriteConnection()) {
            connection.setAutoCommit(false);
            Account account = findById(connection, id);
            if (account == null || account.isClosed()) {
                throw new IllegalArgumentException("Account is missing or already closed.");
            }
            if (account.getBalance().signum() != 0) {
                throw new IllegalArgumentException("Only accounts with a zero balance can be closed.");
            }
            try (PreparedStatement statement = connection.prepareStatement(
                    "UPDATE accounts SET closed = 1 WHERE id = ?")) {
                statement.setLong(1, id);
                statement.executeUpdate();
            }
            connection.setAutoCommit(true);
        }
    }

    /** Permanently deletes only open accounts without transaction history. */
    @Override
    public boolean delete(long id) throws SQLException {
        try (Connection connection = DBConnection.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "DELETE FROM accounts WHERE id = ? AND closed = 0 "
                             + "AND NOT EXISTS (SELECT 1 FROM transactions WHERE sender_account_id = accounts.id "
                             + "OR receiver_account_id = accounts.id)")) {
            statement.setLong(1, id);
            return statement.executeUpdate() > 0;
        }
    }

    /** Converts the current result row into the Account model. */
    private static Account readAccount(ResultSet results) throws SQLException {
        Account account = new Account(
                results.getLong("id"),
                results.getString("holder_name"),
                new BigDecimal(results.getString("balance")));
        account.setClosed(results.getBoolean("closed"));
        return account;
    }
}
