package com.payguard;

import com.payguard.fraud.FraudDetector;
import com.payguard.model.Transaction;
import com.payguard.model.TransactionStatus;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

import static com.payguard.model.TransactionStatus.FAILED;
import static com.payguard.model.TransactionStatus.PENDING;
import static com.payguard.model.TransactionStatus.SUCCESS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FraudAndReportsTest {
    private static final LocalDateTime START = LocalDateTime.of(2026, 1, 1, 12, 0);

    @Test
    void highAmountRuleUsesStrictThreshold() {
        Predicate<Transaction> rule = FraudDetector.highAmountRule();
        assertFalse(rule.test(transaction(1, 1, 2, "10000.00", 0, PENDING)));
        assertTrue(rule.test(transaction(2, 1, 2, "10000.01", 0, PENDING)));
    }

    @Test
    void rapidRuleUsesInclusiveWindowForSameSender() {
        Transaction fourth = transaction(4, 1, 2, "1", 60, PENDING);
        Predicate<Transaction> rule = FraudDetector.rapidRule(List.of(
                transaction(1, 1, 2, "1", 0, PENDING),
                transaction(2, 1, 2, "1", 10, PENDING),
                transaction(3, 1, 2, "1", 20, PENDING),
                fourth, transaction(5, 3, 2, "1", 40, PENDING)));
        assertTrue(rule.test(fourth));
        assertFalse(rule.test(transaction(6, 1, 2, "1", 59, PENDING)));
        assertFalse(rule.test(transaction(7, 1, 2, "1", 61, PENDING)));
    }

    @Test
    void repeatedFailureRuleCountsOnlyFailedRowsForSender() {
        Transaction failed = transaction(1, 1, 3, "1", 0, FAILED);
        Transaction otherSender = transaction(4, 2, 3, "1", 0, FAILED);
        Transaction succeeded = transaction(5, 1, 3, "1", 0, SUCCESS);
        Predicate<Transaction> rule = FraudDetector.repeatedFailureRule(List.of(failed,
                transaction(2, 1, 3, "1", 1, FAILED), transaction(3, 1, 3, "1", 2, FAILED),
                otherSender, succeeded));
        assertTrue(rule.test(failed));
        assertFalse(rule.test(otherSender));
        assertFalse(rule.test(succeeded));
    }

    @Test
    void senderAndReceiverReportsUseSuccessfulPaymentsOnly() {
        List<Transaction> history = new ArrayList<>(IntStream.rangeClosed(1, 6)
                .mapToObj(id -> transaction(id, id, 10, "1", 0, SUCCESS))
                .toList());
        history.add(transaction(7, 4, 9, "2", 0, SUCCESS));
        history.add(transaction(8, 4, 8, "2", 0, FAILED));
        Transaction refund = transaction(9, 10, 7, "1", 0, SUCCESS);
        refund.setRefundOfTransactionId(1L);
        history.add(refund);

        assertEquals(List.of(4L, 1L, 2L, 3L, 5L), TransactionReports.topSenders(history).stream()
                .map(TransactionReports.SenderSummary::accountId).toList());
        assertEquals(2L, TransactionReports.topSenders(history).get(0).paymentCount());
        assertEquals(List.of(9L, 10L), TransactionReports.distinctReceivers(history));
    }

    @Test
    void transactionPagesUseNewestFirstAndHandleEmptyPage() {
        List<Transaction> history = IntStream.rangeClosed(1, 11)
                .mapToObj(id -> transaction(id, 1, 2, "1", id, SUCCESS))
                .toList();
        assertEquals(10, TransactionReports.page(history, 1).size());
        assertEquals(11L, TransactionReports.page(history, 1).get(0).getId());
        assertEquals(List.of(1L), TransactionReports.page(history, 2).stream().map(Transaction::getId).toList());
        assertTrue(TransactionReports.page(history, 3).isEmpty());
        assertThrows(IllegalArgumentException.class, () -> TransactionReports.page(history, 0));
    }

    private static Transaction transaction(long id, long sender, long receiver, String amount, int seconds,
                                           TransactionStatus status) {
        Transaction transaction = new Transaction(id, sender, receiver, new BigDecimal(amount));
        transaction.setTimestamp(START.plusSeconds(seconds));
        transaction.setStatus(status);
        return transaction;
    }
}
