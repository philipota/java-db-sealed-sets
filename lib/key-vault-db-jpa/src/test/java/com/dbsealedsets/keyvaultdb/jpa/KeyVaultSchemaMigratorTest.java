package com.dbsealedsets.keyvaultdb.jpa;

import com.dbsealedsets.keyvaultdb.KeyVaultDbException;
import com.dbsealedsets.keyvaultdb.KeyVaultErrorCode;
import com.dbsealedsets.keyvaultdb.KeyVaultTableName;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

class KeyVaultSchemaMigratorTest {

    private final TestDatabase database = new TestDatabase();
    private final DataSource dataSource = database.dataSource();
    private final List<KeyVaultTableName> tables = new ArrayList<>();

    @AfterEach
    void cleanUp() {
        for (KeyVaultTableName table : tables) {
            database.cleanup(dataSource, table);
        }
    }

    @Test
    void validateFailsOnEmptySchemaAndSucceedsAfterMigrate() {
        KeyVaultTableName table = table("");

        KeyVaultDbException missing = assertThrows(KeyVaultDbException.class,
                () -> KeyVaultSchemaMigrator.validate(dataSource, database.dbKind(), table,
                        KeyVaultSchemaMigrator.DEFAULT_CHANGELOG_TABLE));
        assertEquals(KeyVaultErrorCode.SCHEMA, missing.code());
        assertEquals(KeyVaultSchemaMigrator.SCHEMA_NOT_MIGRATED_MESSAGE, missing.getMessage());

        KeyVaultSchemaMigrator.migrate(dataSource, database.dbKind(), table,
                KeyVaultSchemaMigrator.DEFAULT_CHANGELOG_TABLE);

        assertDoesNotThrow(() -> KeyVaultSchemaMigrator.validate(dataSource, database.dbKind(), table,
                KeyVaultSchemaMigrator.DEFAULT_CHANGELOG_TABLE));
    }

    @Test
    void schemaPreflightRejectsMissingSchema() {
        String missingSchema = "absent_" + database.uniquePrefix();
        KeyVaultTableName table = table(missingSchema);

        KeyVaultDbException missing = assertThrows(KeyVaultDbException.class,
                () -> KeyVaultSchemaMigrator.migrate(dataSource, database.dbKind(), table,
                        KeyVaultSchemaMigrator.DEFAULT_CHANGELOG_TABLE));
        assertEquals(KeyVaultErrorCode.SCHEMA, missing.code());
        assertEquals("configured schema does not exist: " + missingSchema, missing.getMessage());
    }

    @Test
    void migratesIntoAnExistingSchema() {
        KeyVaultTableName table = table(database.currentSchema(dataSource));

        assertDoesNotThrow(() -> KeyVaultSchemaMigrator.migrate(dataSource, database.dbKind(), table,
                KeyVaultSchemaMigrator.DEFAULT_CHANGELOG_TABLE));
        assertDoesNotThrow(() -> KeyVaultSchemaMigrator.validate(dataSource, database.dbKind(), table,
                KeyVaultSchemaMigrator.DEFAULT_CHANGELOG_TABLE));
    }

    @Test
    void heldChangelogLockFailsTransient() throws Exception {
        KeyVaultTableName table = table("");
        KeyVaultSchemaMigrator.migrate(dataSource, database.dbKind(), table,
                KeyVaultSchemaMigrator.DEFAULT_CHANGELOG_TABLE);

        setChangelogLock(table, true, Timestamp.from(Instant.now()));

        // A one-second budget is honoured exactly: the wait loop has second
        // precision, unlike Liquibase's whole-minute lock timeout.
        KeyVaultDbException failure = assertThrows(KeyVaultDbException.class,
                () -> KeyVaultSchemaMigrator.migrate(dataSource, database.dbKind(), table,
                        KeyVaultSchemaMigrator.DEFAULT_CHANGELOG_TABLE, 1, 1, 0));
        assertEquals(KeyVaultErrorCode.TRANSIENT, failure.code());
    }

    @Test
    void staleChangelogLockIsReleased() throws Exception {
        KeyVaultTableName table = table("");
        KeyVaultSchemaMigrator.migrate(dataSource, database.dbKind(), table,
                KeyVaultSchemaMigrator.DEFAULT_CHANGELOG_TABLE);

        setChangelogLock(table, true, Timestamp.from(Instant.now().minusSeconds(3_600)));

        assertDoesNotThrow(() -> KeyVaultSchemaMigrator.migrate(dataSource, database.dbKind(), table,
                KeyVaultSchemaMigrator.DEFAULT_CHANGELOG_TABLE, 1, 1, 1));
        assertFalse(isChangelogLocked(table), "the stale changelog lock must be released");
    }

    @Test
    void unknownSchemaManagementModeIsRejected() {
        KeyVaultDbException exception = assertThrows(KeyVaultDbException.class,
                () -> SchemaManagement.parse("drop-and-recreate"));
        assertEquals(KeyVaultErrorCode.VALIDATION, exception.code());
    }

    @Test
    void knownSchemaManagementModesAreParsedCaseInsensitively() {
        assertEquals(SchemaManagement.NONE, SchemaManagement.parse("none"));
        assertEquals(SchemaManagement.VALIDATE, SchemaManagement.parse("VALIDATE"));
        assertEquals(SchemaManagement.MIGRATE, SchemaManagement.parse(" Migrate "));
        assertEquals(SchemaManagement.VALIDATE, SchemaManagement.parse(null));
    }

    private KeyVaultTableName table(String schema) {
        KeyVaultTableName table = new KeyVaultTableName(
                database.uniquePrefix() + "_", schema, database.dbKind());
        tables.add(table);
        return table;
    }

    /** Targets the lock table derived from the default changelog table. */
    private void setChangelogLock(KeyVaultTableName table, boolean locked, Timestamp granted)
            throws SQLException {
        String lockTable = lockTableName(table);
        try (Connection connection = dataSource.getConnection()) {
            if (lockRowExists(connection, lockTable)) {
                try (PreparedStatement update = connection.prepareStatement(
                        "UPDATE " + lockTable + " SET LOCKED = ?, LOCKGRANTED = ? WHERE ID = 1")) {
                    update.setBoolean(1, locked);
                    update.setTimestamp(2, granted);
                    update.executeUpdate();
                }
                return;
            }
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO " + lockTable
                            + " (ID, LOCKED, LOCKGRANTED, LOCKEDBY) VALUES (1, ?, ?, ?)")) {
                insert.setBoolean(1, locked);
                insert.setTimestamp(2, granted);
                insert.setString(3, "test");
                insert.executeUpdate();
            }
        }
    }

    private boolean isChangelogLocked(KeyVaultTableName table) throws SQLException {
        String lockTable = lockTableName(table);
        try (Connection connection = dataSource.getConnection();
             PreparedStatement query = connection.prepareStatement(
                     "SELECT LOCKED FROM " + lockTable + " WHERE ID = 1");
             ResultSet result = query.executeQuery()) {
            return result.next() && result.getBoolean(1);
        }
    }

    private boolean lockRowExists(Connection connection, String lockTable) throws SQLException {
        try (PreparedStatement query = connection.prepareStatement(
                "SELECT ID FROM " + lockTable + " WHERE ID = 1");
             ResultSet result = query.executeQuery()) {
            return result.next();
        }
    }

    private static String lockTableName(KeyVaultTableName table) {
        String changelog = KeyVaultSchemaMigrator.changelogTable(
                KeyVaultSchemaMigrator.DEFAULT_CHANGELOG_TABLE, table);
        String lock = KeyVaultSchemaMigrator.lockTable(changelog);
        return table.schema().isEmpty() ? lock : table.schema() + "." + lock;
    }
}
