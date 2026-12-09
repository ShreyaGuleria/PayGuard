package com.payguard;

import com.payguard.model.Transaction;
import com.payguard.model.TransactionStatus;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Collectors;

/** Builds the console reports from a snapshot of stored transactions. */
final class TransactionReports {
    static final int PAGE_SIZE = 10;

    private TransactionReports() {
    }

    record SenderSummary(long accountId, long paymentCount) {
    }

    static List<SenderSummary> topSenders(List<Transaction> transactions) {
        return transactions.stream()
                .filter(TransactionReports::isSuccessfulPayment)
                .collect(Collectors.groupingBy(Transaction::getSenderAccountId, Collectors.counting()))
                .entrySet().stream()
                .map(entry -> new SenderSummary(entry.getKey(), entry.getValue()))
                .sorted(Comparator.comparingLong(SenderSummary::paymentCount).reversed()
                        .thenComparingLong(SenderSummary::accountId))
                .limit(5)
                .toList();
    }

    static List<Long> distinctReceivers(List<Transaction> transactions) {
        return transactions.stream()
                .filter(TransactionReports::isSuccessfulPayment)
                .map(Transaction::getReceiverAccountId)
                .distinct()
                .sorted()
                .toList();
    }

    static List<Transaction> page(List<Transaction> transactions, int pageNumber) {
        if (pageNumber < 1) {
            throw new IllegalArgumentException("Page number must be at least 1.");
        }
        return transactions.stream()
                .sorted(Comparator.comparing(Transaction::getTimestamp)
                        .thenComparingLong(Transaction::getId).reversed())
                .skip((pageNumber - 1L) * PAGE_SIZE)
                .limit(PAGE_SIZE)
                .toList();
    }

    private static boolean isSuccessfulPayment(Transaction transaction) {
        return transaction.getStatus() == TransactionStatus.SUCCESS
                && transaction.getRefundOfTransactionId() == null;
    }
}
