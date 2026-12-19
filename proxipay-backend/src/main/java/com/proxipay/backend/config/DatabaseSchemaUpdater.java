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
 * Keeps {@code wallet_transactions} enum-backed columns usable on existing
 * databases.
 *
 * <p>Hibernate {@code ddl-auto=update} creates the enum CHECK constraint and H2
 * native enum columns the first time the table is created, but it never widens
 * them when new enum values are added. Without this, an old local database
 * rejects newer providers (for example {@code GOOPTION_TAG}) or rejects
 * {@code PENDING}/{@code FAILED} transaction statuses altogether.</p>
 */
@Component
public class DatabaseSchemaUpdater implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(DatabaseSchemaUpdater.class);

    private static final String PROVIDER_VALUES =
            "('UPI', 'PHONEPE', 'GOOGLE_PAY', 'BHIM_UPI', 'PAYTM', 'TERMINAL_NFC', 'GOOPTION_TAG')";

    /**
     * H2 stores Java enums as a native {@code enum} column type whose allowed
     * values are frozen at creation time. Converting to VARCHAR lets new enum
     * constants through. Column names come from this constant map, never from
     * user input.
     */
    private static final Map<String, String> ENUM_COLUMNS = Map.of(
            "provider", "VARCHAR(30)",
            "status", "VARCHAR(20)",
            "type", "VARCHAR(20)"
    );

    private final JdbcTemplate jdbcTemplate;

    public DatabaseSchemaUpdater(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public void run(ApplicationArguments args) {
        migrateEnumColumns();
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

    private void migrateEnumColumns() {
        for (Map.Entry<String, String> entry : ENUM_COLUMNS.entrySet()) {
            migrateEnumColumn(entry.getKey(), entry.getValue());
        }
    }

    private void migrateEnumColumn(String column, String sqlType) {
        try {
            List<Map<String, Object>> columns = jdbcTemplate.queryForList(
                    "SELECT data_type FROM information_schema.columns "
                            + "WHERE lower(table_name) = 'wallet_transactions' "
                            + "  AND lower(column_name) = ?",
                    column
            );
            for (Map<String, Object> row : columns) {
                String type = String.valueOf(row.get("data_type"));
                if (!"enum".equalsIgnoreCase(type)) {
                    continue;
                }
                log.info("Converting wallet_transactions.{} from enum to {}", column, sqlType);
                jdbcTemplate.execute(
                        "ALTER TABLE wallet_transactions ALTER COLUMN " + column
                                + " SET DATA TYPE " + sqlType);
            }
        } catch (Exception e) {
            log.warn("Could not convert wallet_transactions.{} column: {}", column, e.getMessage());
        }
    }

    private static String quoteIdentifier(String name) {
        if (name.matches("[A-Za-z0-9_]+")) {
            return name;
        }
        return "\"" + name.replace("\"", "\"\"") + "\"";
    }
}
