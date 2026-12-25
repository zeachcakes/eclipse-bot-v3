package com.clashofclans.eclipse.catalog.server;

import static com.clashofclans.eclipse.catalog.jooq.tables.Item.ITEM;

import java.util.Objects;
import java.util.function.IntSupplier;
import org.jooq.DSLContext;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionTemplate;

/** Runs each query in one JDBC transaction on the calling thread. */
@Repository
public class JdbcItemRepository {
    private final IntSupplier countQuery;
    private final TransactionOperations transactions;

    @Autowired
    public JdbcItemRepository(DSLContext dsl, PlatformTransactionManager transactionManager) {
        this(() -> dsl.fetchCount(ITEM), new TransactionTemplate(transactionManager));
    }

    // Keep SQL and transactions controllable in unit tests without a database or agent instrumentation.
    JdbcItemRepository(IntSupplier countQuery, TransactionOperations transactions) {
        this.countQuery = countQuery;
        this.transactions = transactions;
    }

    public int countItems() {
        return Objects.requireNonNull(transactions.execute(status -> countQuery.getAsInt()));
    }
}
