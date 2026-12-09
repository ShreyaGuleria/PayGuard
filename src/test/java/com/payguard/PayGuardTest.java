package com.payguard;

import com.payguard.dao.AccountDAO;
import com.payguard.dao.DBConnection;
import com.payguard.dao.TransactionDAO;
import com.payguard.io.CsvImporter;
import com.payguard.model.Account;
import com.payguard.model.Transaction;
import com.payguard.model.TransactionStatus;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@ResourceLock(Resources.SYSTEM_PROPERTIES)
class PayGuardTest {
    @TempDir
    Path workDir;

    private final AccountDAO accounts = new AccountDAO();
    private final TransactionDAO transactions = new TransactionDAO();
    private String previousDatabasePath;

    @BeforeEach
    void initializeDatabase() throws SQLException {
        previousDatabasePath = System.setProperty("payguard.db.path", workDir.resolve("test.db").toString());
        DBConnection.initializeDatabase();
    }

    @AfterEach
    void restoreDatabasePath() {
        if (previousDatabasePath == null) {
            System.clearProperty("payguard.db.path");
        } else {
            System.setProperty("payguard.db.path", previousDatabasePath);
        }
    }

    @Test
    void successfulPaymentPersistsBothBalancesAndTransaction() throws SQLException {
        Account sender = account("Sender", "100.25");
        Account receiver = account("Receiver", "0.00");
        Transaction payment = pay(sender, receiver, "75.10");

        assertEquals(TransactionStatus.SUCCESS, transactions.findById(payment.getId()).getStatus());
        assertBalance(sender, "25.15");
        assertBalance(receiver, "75.10");
    }

    @Test
    void insufficientFundsRecordsFailureWithoutMovingMoney() throws SQLException {
        Account sender = account("Sender", "10.00");
        Account receiver = account("Receiver", "0.00");
        Transaction payment = pay(sender, receiver, "10.01");

        assertEquals(TransactionStatus.FAILED, transactions.findById(payment.getId()).getStatus());
        assertBalance(sender, "10.00");
        assertBalance(receiver, "0.00");
    }

    @Test
    void selfPaymentRecordsFailureWithoutMovingMoney() throws SQLException {
        Account account = account("Sender", "20.00");
        Transaction payment = pay(account, account, "1.00");

        assertEquals(TransactionStatus.FAILED, transactions.findById(payment.getId()).getStatus());
        assertBalance(account, "20.00");
    }

    @Test
    void concurrentPaymentsCannotOverspendSharedSender() throws Exception {
        Account sender = account("Sender", "1000.00");
        Account receiver = account("Receiver", "0.00");
        Transaction first = transaction(sender, receiver, "800.00");
        Transaction second = transaction(sender, receiver, "800.00");
        Main application = applicationFor(sender, receiver);
        ExecutorService workers = Executors.newFixedThreadPool(2);
        try {
            List<Callable<Void>> payments = List.of(
                    Executors.callable(() -> application.processTransaction(first), null),
                    Executors.callable(() -> application.processTransaction(second), null));
            for (Future<Void> result : workers.invokeAll(payments, 5, TimeUnit.SECONDS)) {
                result.get();
            }
        } finally {
            workers.shutdownNow();
        }

        assertEquals(List.of(TransactionStatus.SUCCESS, TransactionStatus.FAILED),
                transactions.findAll().stream().map(Transaction::getStatus).toList());
        assertBalance(sender, "200.00");
        assertBalance(receiver, "800.00");
    }

    @Test
    void csvKeepsQuotedNameAndSkipsInvalidRows() throws Exception {
        Path csv = workDir.resolve("accounts.csv");
        Files.writeString(csv, """
                holder_name,balance
                "Rao, Meera",250.50
                Bad number,no
                Negative,-1
                Zero,0
                """);
        new CsvImporter().importAccounts(csv, accounts);

        List<Account> imported = accounts.findAll();
        assertEquals(List.of("Rao, Meera", "Zero"), imported.stream().map(Account::getHolderName).toList());
        assertBalance(imported.get(0), "250.50");
        assertBalance(imported.get(1), "0");
    }

    @Test
    void renamePreservesBalanceAndClosureRequiresZero() throws SQLException {
        Account funded = account("Original", "10.00");
        Account empty = account("Empty", "0.000");
        assertTrue(accounts.rename(funded.getId(), "Renamed"));
        assertThrows(IllegalArgumentException.class, () -> accounts.close(funded.getId()));
        accounts.close(empty.getId());

        assertEquals("Renamed", accounts.findById(funded.getId()).getHolderName());
        assertBalance(funded, "10.00");
        assertFalse(accounts.findById(funded.getId()).isClosed());
        assertTrue(accounts.findById(empty.getId()).isClosed());
    }

    @Test
    void refundLinksOriginalRestoresBalancesAndRejectsDuplicate() throws SQLException {
        Account sender = account("Sender", "100.25");
        Account receiver = account("Receiver", "0");
        Transaction payment = pay(sender, receiver, "75.10");
        long refundId = transactions.refund(payment.getId());

        Transaction refund = transactions.findById(refundId);
        assertEquals(Long.valueOf(payment.getId()), refund.getRefundOfTransactionId());
        assertEquals(receiver.getId(), refund.getSenderAccountId());
        assertEquals(sender.getId(), refund.getReceiverAccountId());
        assertEquals("Payment has already been refunded.", assertThrows(IllegalArgumentException.class,
                () -> transactions.refund(payment.getId())).getMessage());
        assertBalance(sender, "100.25");
        assertBalance(receiver, "0");
        assertEquals(2, transactions.findAll().size());
    }

    @Test
    void failedRefundInsertRollsBackBothBalances() throws SQLException {
        Account sender = account("Sender", "100.25");
        Account receiver = account("Receiver", "0");
        Transaction payment = pay(sender, receiver, "75.10");
        try (var connection = DBConnection.getConnection();
             var trigger = connection.prepareStatement("""
                     CREATE TRIGGER reject_refund BEFORE INSERT ON transactions
                     WHEN NEW.refund_of IS NOT NULL
                     BEGIN SELECT RAISE(ABORT, 'test refund insert failure'); END
                     """)) {
            trigger.executeUpdate();
        }

        assertTrue(assertThrows(SQLException.class, () -> transactions.refund(payment.getId()))
                .getMessage().contains("test refund insert failure"));
        assertBalance(sender, "25.15");
        assertBalance(receiver, "75.10");
        assertEquals(1, transactions.findAll().size());
    }

    private Account account(String name, String balance) throws SQLException {
        Account account = new Account(0, name, new BigDecimal(balance));
        accounts.create(account);
        return account;
    }

    private void assertBalance(Account account, String expected) throws SQLException {
        assertEquals(0, accounts.findById(account.getId()).getBalance().compareTo(new BigDecimal(expected)));
    }

    private static Main applicationFor(Account sender, Account receiver) {
        Main application = new Main();
        application.setAccountsForProcessing(List.of(sender, receiver));
        return application;
    }

    private static Transaction transaction(Account sender, Account receiver, String amount) {
        return new Transaction(0, sender.getId(), receiver.getId(), new BigDecimal(amount));
    }

    private static Transaction pay(Account sender, Account receiver, String amount) {
        Transaction payment = transaction(sender, receiver, amount);
        applicationFor(sender, receiver).processTransaction(payment);
        return payment;
    }
}
