package com.dbsealedsets.keyvaultdb.jpa;

import org.hibernate.boot.model.naming.Identifier;
import org.hibernate.boot.model.naming.PhysicalNamingStrategy;
import org.hibernate.boot.model.naming.PhysicalNamingStrategyStandardImpl;
import org.hibernate.engine.jdbc.env.spi.JdbcEnvironment;
import org.junit.jupiter.api.Test;

import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class KeyVaultNamingStrategyTest {

    private static final JdbcEnvironment NO_CONTEXT = null;

    @Test
    void prefixesKeyVaultTableAndLeavesOtherEntitiesUnchanged() {
        KeyVaultNamingStrategy strategy =
                new KeyVaultNamingStrategy("kv_", "", new PhysicalNamingStrategyStandardImpl());

        assertEquals("kv_secret_sets", table(strategy, SecretSetEntity.TABLE));
        assertEquals("other_entity", table(strategy, "other_entity"));
        assertEquals("other_schema", schema(strategy, "other_schema"));
        assertEquals("other_column", strategy
                .toPhysicalColumnName(Identifier.toIdentifier("other_column"), NO_CONTEXT)
                .getText());
    }

    @Test
    void appliesSchemaAsIdentifierRatherThanDottedTableName() {
        KeyVaultNamingStrategy strategy =
                new KeyVaultNamingStrategy("demo_", "vault", new PhysicalNamingStrategyStandardImpl());

        Identifier table = strategy.toPhysicalTableName(
                Identifier.toIdentifier(SecretSetEntity.TABLE), NO_CONTEXT);
        assertEquals("demo_secret_sets", table.getText());
        assertEquals("vault", strategy.toPhysicalSchemaName(null, NO_CONTEXT).getText());
    }

    @Test
    void delegatesNonKeyVaultNamesButKeepsOwnTableMapping() {
        KeyVaultNamingStrategy strategy =
                new KeyVaultNamingStrategy("kv_", "", new UpperCaseNamingStrategy());

        assertEquals("OTHER_ENTITY", table(strategy, "other_entity"));
        assertEquals("OTHER_COLUMN", strategy.toPhysicalColumnName(
                Identifier.toIdentifier("other_column"), NO_CONTEXT).getText());
        // The key-vault table keeps its own mapping and is not re-processed by
        // the delegate.
        assertEquals("kv_secret_sets", table(strategy, SecretSetEntity.TABLE));
    }

    @Test
    void refusesToDelegateToItself() {
        KeyVaultNamingStrategy strategy =
                new KeyVaultNamingStrategy("kv_", "", new PhysicalNamingStrategyStandardImpl());
        assertThrows(IllegalStateException.class,
                () -> new KeyVaultNamingStrategy("kv_", "", strategy));
    }

    @Test
    void noArgConstructorDelegatesToTheConfiguredSystemPropertyStrategy() {
        withSystemProperty(KeyVaultNamingStrategy.HIBERNATE_DELEGATE_PROPERTY,
                UpperCaseNamingStrategy.class.getName(), () -> {
                    KeyVaultNamingStrategy strategy = new KeyVaultNamingStrategy();
                    assertEquals("OTHER_ENTITY", table(strategy, "other_entity"));
                    assertEquals("kv_secret_sets", table(strategy, SecretSetEntity.TABLE));
                });
    }

    @Test
    void failsClearlyWhenConfiguredDelegateCannotBeInstantiated() {
        withSystemProperty(KeyVaultNamingStrategy.HIBERNATE_DELEGATE_PROPERTY,
                "does.not.Exist", () -> {
                    IllegalStateException exception = assertThrows(IllegalStateException.class,
                            KeyVaultNamingStrategy::new);
                    assertTrue(exception.getMessage().contains("does.not.Exist"));
                });
    }

    private static void withSystemProperty(String key, String value, Runnable action) {
        String previous = System.getProperty(key);
        System.setProperty(key, value);
        try {
            action.run();
        } finally {
            if (previous == null) {
                System.clearProperty(key);
            } else {
                System.setProperty(key, previous);
            }
        }
    }

    private static String table(PhysicalNamingStrategy strategy, String logicalName) {
        return strategy.toPhysicalTableName(Identifier.toIdentifier(logicalName), NO_CONTEXT)
                .getText();
    }

    private static String schema(PhysicalNamingStrategy strategy, String logicalName) {
        return strategy.toPhysicalSchemaName(Identifier.toIdentifier(logicalName), NO_CONTEXT)
                .getText();
    }

    /** Small test delegate proving composition for application entities. */
    static final class UpperCaseNamingStrategy implements PhysicalNamingStrategy {

        @Override
        public Identifier toPhysicalCatalogName(Identifier logicalName, JdbcEnvironment context) {
            return upper(logicalName);
        }

        @Override
        public Identifier toPhysicalSchemaName(Identifier logicalName, JdbcEnvironment context) {
            return upper(logicalName);
        }

        @Override
        public Identifier toPhysicalTableName(Identifier logicalName, JdbcEnvironment context) {
            return upper(logicalName);
        }

        @Override
        public Identifier toPhysicalSequenceName(Identifier logicalName, JdbcEnvironment context) {
            return upper(logicalName);
        }

        @Override
        public Identifier toPhysicalColumnName(Identifier logicalName, JdbcEnvironment context) {
            return upper(logicalName);
        }

        private static Identifier upper(Identifier logicalName) {
            return logicalName == null ? null
                    : Identifier.toIdentifier(logicalName.getCanonicalName().toUpperCase(Locale.ROOT));
        }
    }
}
