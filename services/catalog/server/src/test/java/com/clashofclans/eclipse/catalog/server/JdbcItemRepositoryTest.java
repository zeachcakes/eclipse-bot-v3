package com.clashofclans.eclipse.catalog.server;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.concurrent.atomic.AtomicInteger;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

class JdbcItemRepositoryTest {
    @Test
    void runsTheQueryInOneCommittedTransactionOnTheCallingThreadAndReturnsTheResult() {
        var transactions = new RecordingTransactionManager();
        var queries = new AtomicInteger();
        var caller = Thread.currentThread();
        var repository = new JdbcItemRepository(() -> {
            assertThat(transactions.active).isTrue();
            assertThat(Thread.currentThread()).isSameAs(caller);
            queries.incrementAndGet();
            return 7;
        }, new TransactionTemplate(transactions));

        assertThat(repository.countItems()).isEqualTo(7);

        assertThat(queries).hasValue(1);
        assertThat(transactions.started).isEqualTo(1);
        assertThat(transactions.committed).isEqualTo(1);
        assertThat(transactions.rolledBack).isZero();
        assertThat(transactions.active).isFalse();
    }

    @Test
    void propagatesTheOriginalFailureAndRollsBack() {
        var transactions = new RecordingTransactionManager();
        var failure = new IllegalStateException("query failed");
        var repository = new JdbcItemRepository(() -> {
            assertThat(transactions.active).isTrue();
            throw failure;
        }, new TransactionTemplate(transactions));

        assertThatThrownBy(repository::countItems).isSameAs(failure);

        assertThat(transactions.started).isEqualTo(1);
        assertThat(transactions.committed).isZero();
        assertThat(transactions.rolledBack).isEqualTo(1);
        assertThat(transactions.active).isFalse();
    }

    private static final class RecordingTransactionManager implements PlatformTransactionManager {
        private boolean active;
        private int started;
        private int committed;
        private int rolledBack;

        @Override
        public TransactionStatus getTransaction(@Nullable TransactionDefinition definition) {
            active = true;
            started++;
            return new SimpleTransactionStatus();
        }

        @Override
        public void commit(TransactionStatus status) {
            assertThat(active).isTrue();
            committed++;
            active = false;
        }

        @Override
        public void rollback(TransactionStatus status) {
            assertThat(active).isTrue();
            rolledBack++;
            active = false;
        }
    }
}
