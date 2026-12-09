/**
 * Module: com.payguard.fraud.FraudDetector
 * Purpose: Flags transactions that match configured suspicious-activity rules.
 * Module lead (reviews and explains this module): Shreya
 * Viva focus: Stream pipelines and named thresholds
 * Concepts used: OOP, Streams, lambdas, java.time
 */
package com.payguard.fraud;

import com.payguard.model.Transaction;
import com.payguard.model.TransactionStatus;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Checks transaction amounts, sender frequency, and repeated failed payments. */
public class FraudDetector {
    public static final BigDecimal HIGH_AMOUNT_THRESHOLD = new BigDecimal("10000.00");
    public static final int MAX_TXNS_IN_WINDOW = 3;
    public static final int WINDOW_SECONDS = 60;
    public static final int MAX_FAILED_ATTEMPTS = 3;

    public static Predicate<Transaction> highAmountRule() {
        return transaction -> transaction.getAmount().compareTo(HIGH_AMOUNT_THRESHOLD) > 0;
    }

    public static Predicate<Transaction> rapidRule(List<Transaction> history) {
        Map<Long, List<LocalDateTime>> timesBySender = history.stream()
                .collect(Collectors.groupingBy(Transaction::getSenderAccountId,
                        Collectors.mapping(Transaction::getTimestamp, Collectors.toList())));

        return candidate -> {
            LocalDateTime end = candidate.getTimestamp();
            LocalDateTime start = end.minusSeconds(WINDOW_SECONDS);
            return timesBySender.getOrDefault(candidate.getSenderAccountId(), List.of()).stream()
                    .filter(time -> !time.isBefore(start) && !time.isAfter(end))
                    .limit(MAX_TXNS_IN_WINDOW + 1L)
                    .count() > MAX_TXNS_IN_WINDOW;
        };
    }

    public static Predicate<Transaction> repeatedFailureRule(List<Transaction> history) {
        Set<Long> sendersWithRepeatedFailures = history.stream()
                .filter(transaction -> transaction.getStatus() == TransactionStatus.FAILED)
                .collect(Collectors.groupingBy(Transaction::getSenderAccountId, Collectors.counting()))
                .entrySet().stream()
                .filter(senderCount -> senderCount.getValue() >= MAX_FAILED_ATTEMPTS)
                .map(Map.Entry::getKey)
                .collect(Collectors.toSet());

        return candidate -> candidate.getStatus() == TransactionStatus.FAILED
                && sendersWithRepeatedFailures.contains(candidate.getSenderAccountId());
    }

    /**
     * Returns transactions that exceed the amount limit.
     * This filter keeps the high-amount rule separate so it is easy to explain and display.
     */
    public List<Transaction> findHighAmountTransactions(List<Transaction> transactions) {
        return transactions.stream()
                .filter(highAmountRule())
                .collect(Collectors.toList());
    }

    /**
     * Returns transactions that exceed the sender's count limit in a rolling time window.
     * The trailing window ends at each candidate, so old transactions outside it do not count.
     */
    public List<Transaction> findRapidTransactions(List<Transaction> transactions) {
        return transactions.stream()
                .filter(rapidRule(transactions))
                .distinct()
                .collect(Collectors.toList());
    }

    /**
     * Returns failed transactions from senders who reached the failure limit.
     * Counting only FAILED rows avoids treating successful payments as failed attempts.
     */
    public List<Transaction> findRepeatedFailureTransactions(List<Transaction> transactions) {
        return transactions.stream()
                .filter(repeatedFailureRule(transactions))
                .collect(Collectors.toList());
    }

    /** Marks and returns each transaction that matches one or more of the three rules. */
    public List<Transaction> flagSuspiciousTransactions(List<Transaction> transactions) {
        // Combine the three rule results and remove duplicates before changing each status.
        List<Transaction> suspicious = Stream.of(
                        findHighAmountTransactions(transactions),
                        findRapidTransactions(transactions),
                        findRepeatedFailureTransactions(transactions))
                .flatMap(List::stream)
                .distinct()
                .collect(Collectors.toList());
        suspicious.forEach(transaction -> transaction.setStatus(TransactionStatus.FLAGGED));
        return suspicious;
    }

}
