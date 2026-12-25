package tech.kayys.numou.commerce.marketplace.infrastructure.outbox;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Objects;

/** Executes aggregate and outbox writes on one JDBC connection and transaction. */
public final class JdbcMarketplaceTransaction {
    @FunctionalInterface
    public interface Work<T> { T execute(Connection connection) throws SQLException; }

    private final DataSource dataSource;

    public JdbcMarketplaceTransaction(DataSource dataSource) {
        this.dataSource = Objects.requireNonNull(dataSource);
    }

    public <T> T execute(Work<T> work) {
        try (Connection connection = dataSource.getConnection()) {
            boolean previousAutoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try {
                T result = work.execute(connection);
                connection.commit();
                return result;
            } catch (Exception failure) {
                try { connection.rollback(); } catch (SQLException rollback) { failure.addSuppressed(rollback); }
                if (failure instanceof RuntimeException runtime) throw runtime;
                throw new IllegalStateException("Marketplace transaction failed", failure);
            } finally {
                try { connection.setAutoCommit(previousAutoCommit); } catch (SQLException ignored) { }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Could not execute marketplace transaction", e);
        }
    }
}
