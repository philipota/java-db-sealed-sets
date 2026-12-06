package com.dbsealedsets.keyvaultdb.jpa;

import com.dbsealedsets.keyvaultdb.KeyVaultDbException;
import com.dbsealedsets.keyvaultdb.KeyVaultErrorCode;
import com.dbsealedsets.keyvaultdb.KeyVaultTableName;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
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
}
