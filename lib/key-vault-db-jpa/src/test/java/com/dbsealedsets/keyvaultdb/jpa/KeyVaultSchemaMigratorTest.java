package com.dbsealedsets.keyvaultdb.jpa;

import com.dbsealedsets.keyvaultdb.KeyVaultDbException;
import com.dbsealedsets.keyvaultdb.KeyVaultErrorCode;
import com.dbsealedsets.keyvaultdb.KeyVaultTableName;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.Statement;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class KeyVaultSchemaMigratorTest {

    private static JdbcDataSource emptyDatabase() {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:schema-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        dataSource.setUser("sa");
        return dataSource;
    }

    @Test
    void validateFailsOnEmptySchemaAndSucceedsAfterMigrate() {
        JdbcDataSource dataSource = emptyDatabase();
        KeyVaultTableName table = new KeyVaultTableName("kv_", "", "h2");

        KeyVaultDbException missing = assertThrows(KeyVaultDbException.class,
                () -> KeyVaultSchemaMigrator.validate(dataSource, "h2", table,
                        KeyVaultSchemaMigrator.DEFAULT_CHANGELOG_TABLE));
        assertEquals(KeyVaultErrorCode.SCHEMA, missing.code());
        assertEquals(KeyVaultSchemaMigrator.SCHEMA_NOT_MIGRATED_MESSAGE, missing.getMessage());

        KeyVaultSchemaMigrator.migrate(dataSource, "h2", table,
                KeyVaultSchemaMigrator.DEFAULT_CHANGELOG_TABLE);

        assertDoesNotThrow(() -> KeyVaultSchemaMigrator.validate(dataSource, "h2", table,
                KeyVaultSchemaMigrator.DEFAULT_CHANGELOG_TABLE));
    }

    @Test
    void schemaPreflightRejectsMissingSchema() {
        JdbcDataSource dataSource = emptyDatabase();
        KeyVaultTableName table = new KeyVaultTableName("kv_", "missing_schema", "h2");

        KeyVaultDbException missing = assertThrows(KeyVaultDbException.class,
                () -> KeyVaultSchemaMigrator.migrate(dataSource, "h2", table,
                        KeyVaultSchemaMigrator.DEFAULT_CHANGELOG_TABLE));
        assertEquals(KeyVaultErrorCode.SCHEMA, missing.code());
        assertEquals("configured schema does not exist: missing_schema", missing.getMessage());
    }

    @Test
    void migratesIntoAnExistingSchema() throws Exception {
        JdbcDataSource dataSource = emptyDatabase();
        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE SCHEMA demo");
        }
        KeyVaultTableName table = new KeyVaultTableName("kv_", "demo", "h2");

        assertDoesNotThrow(() -> KeyVaultSchemaMigrator.migrate(dataSource, "h2", table,
                KeyVaultSchemaMigrator.DEFAULT_CHANGELOG_TABLE));
        assertDoesNotThrow(() -> KeyVaultSchemaMigrator.validate(dataSource, "h2", table,
                KeyVaultSchemaMigrator.DEFAULT_CHANGELOG_TABLE));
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
}
