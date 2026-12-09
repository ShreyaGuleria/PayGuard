package com.payguard.thread;

import com.payguard.queue.TransactionQueue;
import java.util.List;

/** Samples queue depth and worker states during a simulation. */
public final class QueueMonitor implements Runnable {
    private final TransactionQueue queue;
    private final List<Thread> workers;

    public QueueMonitor(TransactionQueue queue, List<Thread> workers) {
        this.queue = queue;
        this.workers = List.copyOf(workers);
    }

    @Override
    public void run() {
        try {
            while (!Thread.currentThread().isInterrupted()) {
                printSnapshot();
                Thread.sleep(250);
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }
    }

    public void printSnapshot() {
        StringBuilder trace = new StringBuilder("Queue ")
                .append(queue.size()).append('/').append(queue.getCapacity());
        for (Thread worker : workers) {
            trace.append(" | ").append(worker.getName()).append('=').append(worker.getState());
        }
        System.out.println(trace);
    }
}
