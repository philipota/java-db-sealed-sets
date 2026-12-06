package com.dbsealedsets.keyvaultdb.jpa;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChangelogNamingTest {

    private static final int MAX_IDENTIFIER_LENGTH = 30;

    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");

    private static final Pattern DECLARATION = Pattern.compile(
            "(?:name|tableName|indexName|uniqueConstraintName):\\s*([^,}\\s]+)");

    @Test
    void everyLiteralIdentifierIsPortable() throws IOException {
        String yaml = read("/db/keyvaultdb/changelog.yaml");
        Matcher matcher = DECLARATION.matcher(yaml);
        List<String> identifiers = new ArrayList<>();
        while (matcher.find()) {
            String value = stripQuotes(matcher.group(1));
            if (value.startsWith("${")) {
                continue;
            }
            identifiers.add(value);
        }

        assertFalse(identifiers.isEmpty(), "no identifiers found in /db/keyvaultdb/changelog.yaml");

        for (String identifier : identifiers) {
            assertTrue(identifier.length() <= MAX_IDENTIFIER_LENGTH,
                    "identifier '" + identifier + "' is " + identifier.length()
                            + " characters long; maximum is " + MAX_IDENTIFIER_LENGTH);
            assertTrue(IDENTIFIER.matcher(identifier).matches(),
                    "identifier '" + identifier + "' does not match ^[A-Za-z_][A-Za-z0-9_]*$");
        }
    }

    private static String stripQuotes(String value) {
        if (value.length() >= 2
                && ((value.startsWith("'") && value.endsWith("'"))
                || (value.startsWith("\"") && value.endsWith("\"")))) {
            return value.substring(1, value.length() - 1);
        }
        return value;
    }

    private static String read(String resource) throws IOException {
        try (InputStream in = ChangelogNamingTest.class.getResourceAsStream(resource)) {
            assertTrue(in != null, "missing classpath resource " + resource);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
