package com.proxipay.backend.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Keeps the {@code wallet_transactions.provider} CHECK constraint in sync with
 * the {@link com.proxipay.backend.entity.PaymentProvider} enum on existing
 * databases.
 *
 * <p>Hibernate {@code ddl-auto=update} creates the enum CHECK constraint the
 * first time the table is created, but it does not widen an existing
 * constraint when new enum values are added. Without this, an old local H2 or
 * PostgreSQL database rejects payments that use a newer provider such as
 * {@code GOOPTION_TAG}.</p>
 */
@Component
public class DatabaseSchemaUpdater implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(DatabaseSchemaUpdater.class);

    private static final String PROVIDER_VALUES =
            "('UPI', 'PHONEPE', 'GOOGLE_PAY', 'BHIM_UPI', 'PAYTM', 'TERMINAL_NFC', 'GOOPTION_TAG')";

    private final JdbcTemplate jdbcTemplate;

    public DatabaseSchemaUpdater(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public void run(ApplicationArguments args) {
        migrateEnumProviderColumn();
        try {
            List<Map<String, Object>> checks = jdbcTemplate.queryForList(
                    "SELECT tc.constraint_name AS constraint_name, cc.check_clause AS check_clause "
                            + "FROM information_schema.table_constraints tc "
                            + "JOIN information_schema.check_constraints cc "
                            + "  ON tc.constraint_name = cc.constraint_name "
                            + " AND tc.constraint_schema = cc.constraint_schema "
                            + "WHERE lower(tc.table_name) = 'wallet_transactions' "
                            + "  AND tc.constraint_type = 'CHECK'"
            );
            for (Map<String, Object> row : checks) {
                String name = String.valueOf(row.get("constraint_name"));
                String clause = String.valueOf(row.get("check_clause")).toLowerCase(Locale.ROOT);
                if (!clause.contains("provider")) {
                    continue;
                }
                if (clause.contains("gooption_tag")) {
                    continue;
                }
                log.info("Widening wallet_transactions provider CHECK constraint {}", name);
                jdbcTemplate.execute(
                        "ALTER TABLE wallet_transactions DROP CONSTRAINT " + quoteIdentifier(name));
                jdbcTemplate.execute(
                        "ALTER TABLE wallet_transactions ADD CONSTRAINT chk_wallet_transactions_provider "
                                + "CHECK (provider IN " + PROVIDER_VALUES + ")");
            }
        } catch (Exception e) {
            log.warn("Could not verify wallet_transactions provider constraint: {}", e.getMessage());
        }
    }

    /**
     * H2 2.x stores the Java enum as a native {@code enum} column type, whose
     * allowed values are frozen when the table is created. Convert that column
     * to plain {@code VARCHAR(30)} so newly added providers (for example
     * {@code GOOPTION_TAG}) are accepted without recreating the database.
     */
    private void migrateEnumProviderColumn() {
        try {
            List<Map<String, Object>> columns = jdbcTemplate.queryForList(
                    "SELECT data_type FROM information_schema.columns "
                            + "WHERE lower(table_name) = 'wallet_transactions' "
                            + "  AND lower(column_name) = 'provider'"
            );
            for (Map<String, Object> row : columns) {
                String type = String.valueOf(row.get("data_type"));
                if (!"enum".equalsIgnoreCase(type)) {
                    continue;
                }
                log.info("Converting wallet_transactions.provider from enum to VARCHAR(30)");
                jdbcTemplate.execute(
                        "ALTER TABLE wallet_transactions ALTER COLUMN provider SET DATA TYPE VARCHAR(30)");
            }
        } catch (Exception e) {
            log.warn("Could not convert wallet_transactions.provider column: {}", e.getMessage());
        }
    }

    private static String quoteIdentifier(String name) {
        if (name.matches("[A-Za-z0-9_]+")) {
            return name;
        }
        return "\"" + name.replace("\"", "\"\"") + "\"";
    }
}
