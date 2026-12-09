package com.payguard;

import com.payguard.dao.AccountDAO;
import com.payguard.dao.DBConnection;
import com.payguard.dao.TransactionDAO;
import com.payguard.model.Account;
import com.payguard.model.Transaction;
import java.math.BigDecimal;
import java.util.List;

/** Run from an isolated working directory to check payment and refund persistence. */
public class RefundCheck {
    public static void main(String[] args) throws Exception {
        DBConnection.initializeDatabase();
        AccountDAO accounts = new AccountDAO();
        TransactionDAO transactions = new TransactionDAO();
        Account sender = new Account(0, "Refund Check Sender", new BigDecimal("100.25"));
        Account receiver = new Account(0, "Refund Check Receiver", BigDecimal.ZERO);
        accounts.create(sender);
        accounts.create(receiver);

        Main application = new Main();
        application.setAccountsForProcessing(List.of(sender, receiver));
        Transaction payment = new Transaction(0, sender.getId(), receiver.getId(), new BigDecimal("75.10"));
        application.processTransaction(payment);
        long refundId = transactions.refund(payment.getId());
        try {
            transactions.refund(payment.getId());
            throw new AssertionError("A second refund was accepted.");
        } catch (IllegalArgumentException expected) {
            if (!expected.getMessage().equals("Payment has already been refunded.")) {
                throw expected;
            }
        }

        Transaction refund = transactions.findById(refundId);
        if (!Long.valueOf(payment.getId()).equals(refund.getRefundOfTransactionId())
                || refund.getSenderAccountId() != receiver.getId()
                || refund.getReceiverAccountId() != sender.getId()
                || accounts.findById(sender.getId()).getBalance().compareTo(new BigDecimal("100.25")) != 0
                || accounts.findById(receiver.getId()).getBalance().signum() != 0) {
            throw new AssertionError("The refund did not restore both balances and link to the payment.");
        }
        System.out.println("Refund restored both balances and rejected a duplicate.");
    }
}
