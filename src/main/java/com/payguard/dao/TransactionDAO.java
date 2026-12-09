/**
 * Module: com.payguard.dao.TransactionDAO
 * Purpose: Saves, finds, updates, and deletes transaction records with JDBC.
 * Module lead (reviews and explains this module): Hitakshi
 * Viva focus: JDBC transactions and rollback
 * Concepts used: JDBC, CRUD, PreparedStatement, java.time
 */
package com.payguard.dao;

import com.payguard.model.Transaction;
import com.payguard.model.TransactionStatus;
import com.payguard.model.Account;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/** Performs transaction CRUD operations for the rest of the application. */
public class TransactionDAO implements Repository<Transaction> {
    private static final String SELECT_TRANSACTION = "SELECT id, sender_account_id, "
            + "receiver_account_id, amount, timestamp, status, refund_of FROM transactions";

    /**
     * Saves the final payment result and, for successful payments, both balances in one transaction.
     * A failure in either balance update or the transaction insert rolls back all database changes.
     */
    public void completePayment(Transaction transaction, Account sender, Account receiver) throws SQLException {
        try (Connection connection = DBConnection.getConnection()) {
            connection.setAutoCommit(false);
            try {
                // Insert first to acquire SQLite's write lock before reading current balances.
                long id = insert(connection, transaction, null);
                if (transaction.getStatus() == TransactionStatus.SUCCESS) {
                    BigDecimal amount = transaction.getAmount();
                    Account storedSender = AccountDAO.findById(connection, sender.getId());
                    Account storedReceiver = AccountDAO.findById(connection, receiver.getId());
                    if (!hasBalance(storedSender, sender.getBalance().add(amount))
                            || !hasBalance(storedReceiver, receiver.getBalance().subtract(amount))) {
                        throw new SQLException("An account balance or closure status changed during the simulation.");
                    }
                    updateBalance(connection, sender.getId(), sender.getBalance());
                    updateBalance(connection, receiver.getId(), receiver.getBalance());
                }
                connection.commit();
                transaction.setId(id);
            } catch (SQLException | RuntimeException exception) {
                connection.rollback();
                throw exception;
            } finally {
                connection.setAutoCommit(true);
            }
        }
    }

    /** Moves the full amount back and links the refund to its original payment. */
    public long refund(long originalId) throws SQLException {
        try (Connection connection = DBConnection.getWriteConnection()) {
            connection.setAutoCommit(false);
            Transaction original = findById(connection, originalId);
            if (original == null || original.getStatus() != TransactionStatus.SUCCESS
                    || original.getRefundOfTransactionId() != null || original.getAmount().signum() <= 0
                    || original.getSenderAccountId() == original.getReceiverAccountId()) {
                throw new IllegalArgumentException("Only successful original payments can be refunded.");
            }
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT id FROM transactions WHERE refund_of = ?")) {
                statement.setLong(1, originalId);
                try (ResultSet results = statement.executeQuery()) {
                    if (results.next()) {
                        throw new IllegalArgumentException("Payment has already been refunded.");
                    }
                }
            }

            Account refundSender = AccountDAO.findById(connection, original.getReceiverAccountId());
            Account refundReceiver = AccountDAO.findById(connection, original.getSenderAccountId());
            if (refundSender == null || refundReceiver == null
                    || refundSender.isClosed() || refundReceiver.isClosed()) {
                throw new IllegalArgumentException("Both accounts must be open to refund a payment.");
            }
            BigDecimal amount = original.getAmount();
            if (refundSender.getBalance().compareTo(amount) < 0) {
                throw new IllegalArgumentException("Original receiver has insufficient balance for the refund.");
            }

            Transaction refund = new Transaction(0, refundSender.getId(), refundReceiver.getId(), amount);
            refund.setStatus(TransactionStatus.SUCCESS);
            updateBalance(connection, refundSender.getId(), refundSender.getBalance().subtract(amount));
            updateBalance(connection, refundReceiver.getId(), refundReceiver.getBalance().add(amount));
            long refundId = insert(connection, refund, originalId);
            connection.setAutoCommit(true);
            return refundId;
        }
    }

    private static boolean hasBalance(Account account, BigDecimal expected) {
        return account != null && !account.isClosed() && account.getBalance().compareTo(expected) == 0;
    }

    private static void updateBalance(Connection connection, long id, BigDecimal balance)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "UPDATE accounts SET balance = ? WHERE id = ? AND closed = 0")) {
            statement.setString(1, balance.toPlainString());
            statement.setLong(2, id);
            if (statement.executeUpdate() != 1) {
                throw new SQLException("Account " + id + " balance was not updated.");
            }
        }
    }

    /** Inserts a transaction and returns its generated database ID. */
    @Override
    public long create(Transaction transaction) throws SQLException {
        try (Connection connection = DBConnection.getConnection()) {
            long id = insert(connection, transaction, null);
            transaction.setId(id);
            return id;
        }
    }

    private static long insert(Connection connection, Transaction transaction, Long refundOf)
            throws SQLException {
        String sql = "INSERT INTO transactions "
                + "(sender_account_id, receiver_account_id, amount, timestamp, status, refund_of) "
                + "VALUES (?, ?, ?, ?, ?, ?)";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setLong(1, transaction.getSenderAccountId());
            statement.setLong(2, transaction.getReceiverAccountId());
            statement.setString(3, transaction.getAmount().toPlainString());
            statement.setString(4, transaction.getTimestamp().toString());
            statement.setString(5, transaction.getStatus().name());
            if (refundOf == null) {
                statement.setNull(6, Types.BIGINT);
            } else {
                statement.setLong(6, refundOf);
            }
            statement.executeUpdate();
            // SQLite keeps this value per connection, so read it before closing this connection.
            try (PreparedStatement idStatement = connection.prepareStatement("SELECT last_insert_rowid()");
                 ResultSet results = idStatement.executeQuery()) {
                return results.getLong(1);
            }
        }
    }

    /** Finds a transaction by ID and returns null when it does not exist. */
    @Override
    public Transaction findById(long id) throws SQLException {
        try (Connection connection = DBConnection.getConnection()) {
            return findById(connection, id);
        }
    }

    private static Transaction findById(Connection connection, long id) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(SELECT_TRANSACTION + " WHERE id = ?")) {
            statement.setLong(1, id);
            try (ResultSet results = statement.executeQuery()) {
                if (results.next()) {
                    return readTransaction(results);
                }
            }
        }
        return null;
    }

    /** Returns every transaction in ID order for display and reporting. */
    @Override
    public List<Transaction> findAll() throws SQLException {
        List<Transaction> transactions = new ArrayList<>();
        String sql = SELECT_TRANSACTION + " ORDER BY id";
        try (Connection connection = DBConnection.getConnection();
             PreparedStatement statement = connection.prepareStatement(sql);
             ResultSet results = statement.executeQuery()) {
            while (results.next()) {
                transactions.add(readTransaction(results));
            }
        }
        return transactions;
    }

    /** Returns transactions marked FLAGGED for the flagged-transactions menu. */
    public List<Transaction> findFlagged() throws SQLException {
        List<Transaction> transactions = new ArrayList<>();
        String sql = SELECT_TRANSACTION + " WHERE status = ? ORDER BY id";
        try (Connection connection = DBConnection.getConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, TransactionStatus.FLAGGED.name());
            try (ResultSet results = statement.executeQuery()) {
                while (results.next()) {
                    transactions.add(readTransaction(results));
                }
            }
        }
        return transactions;
    }

    /** Updates a transaction that has no refund link. */
    @Override
    public boolean update(Transaction transaction) throws SQLException {
        String sql = "UPDATE transactions SET sender_account_id = ?, receiver_account_id = ?, "
                + "amount = ?, timestamp = ?, status = ? WHERE id = ? AND refund_of IS NULL "
                + "AND NOT EXISTS (SELECT 1 FROM transactions AS refund WHERE refund.refund_of = transactions.id)";
        try (Connection connection = DBConnection.getConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setLong(1, transaction.getSenderAccountId());
            statement.setLong(2, transaction.getReceiverAccountId());
            statement.setString(3, transaction.getAmount().toPlainString());
            statement.setString(4, transaction.getTimestamp().toString());
            statement.setString(5, transaction.getStatus().name());
            statement.setLong(6, transaction.getId());
            return statement.executeUpdate() > 0;
        }
    }

    /** Deletes a transaction that has no refund link. */
    @Override
    public boolean delete(long id) throws SQLException {
        try (Connection connection = DBConnection.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "DELETE FROM transactions WHERE id = ? AND refund_of IS NULL "
                             + "AND NOT EXISTS (SELECT 1 FROM transactions AS refund "
                             + "WHERE refund.refund_of = transactions.id)")) {
            statement.setLong(1, id);
            return statement.executeUpdate() > 0;
        }
    }

    /** Converts the current result row back into a Transaction model. */
    private static Transaction readTransaction(ResultSet results) throws SQLException {
        Transaction transaction = new Transaction(
                results.getLong("id"),
                results.getLong("sender_account_id"),
                results.getLong("receiver_account_id"),
                new BigDecimal(results.getString("amount")));
        transaction.setTimestamp(LocalDateTime.parse(results.getString("timestamp")));
        transaction.setStatus(TransactionStatus.valueOf(results.getString("status")));
        long refundOf = results.getLong("refund_of");
        if (!results.wasNull()) {
            transaction.setRefundOfTransactionId(refundOf);
        }
        return transaction;
    }
}
