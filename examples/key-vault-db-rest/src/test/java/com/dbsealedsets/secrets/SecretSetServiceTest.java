package com.dbsealedsets.secrets;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.extension.ExtendWith;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
@ExtendWith(DbResetExtension.class)
@QuarkusTest
public class SecretSetServiceTest {
    @Inject SecretSetService svc;
    @Test void crudEncryptedSet() throws Exception {
        UUID owner = UuidV7.generate();
        var a = svc.createSet(owner, "db-prod", Map.of("user", "svc_a", "password", "passA"));
        assertEquals("passA", svc.readSetById(owner, a.id()).get("password"));
        svc.updateEntry(owner, a.id(), "toto", "valeur_toto");
        assertEquals("valeur_toto", svc.readEntry(owner, a.id(), "toto").orElseThrow());
        svc.deleteSet(owner, a.id());
        assertEquals(0, svc.countSets(owner));
    }
    @Test void multipleSetsSameName() throws Exception {
        UUID owner = UuidV7.generate();
        var a = svc.createSet(owner, "same", Map.of("k", "v1"));
        var b = svc.createSet(owner, "same", Map.of("k", "v2"));
        assertNotEquals(a.id(), b.id());
        assertEquals(2, svc.countSets(owner));
        assertEquals(2, svc.listSetsByName(owner, "same").size());
        assertEquals("v1", svc.readSetById(owner, a.id()).get("k"));
        assertEquals("v2", svc.readSetById(owner, b.id()).get("k"));
        svc.deleteAllSets(owner);
        assertEquals(0, svc.countSets(owner));
    }
    @Test void bulkCreate() throws Exception {
        UUID owner = UuidV7.generate();
        var sets = svc.createSets(owner, Map.of("db", Map.of("p", "1"), "stripe", Map.of("k", "2")));
        assertEquals(2, sets.size());
        assertEquals(2, svc.listSets(owner).size());
        svc.deleteAllSets(owner);
    }
    @Test void updateWholeSet() throws Exception {
        UUID owner = UuidV7.generate();
        var a = svc.createSet(owner, "s", Map.of("a", "1"));
        svc.updateSet(owner, a.id(), Map.of("a", "2", "b", "3"));
        Map<String,String> m = svc.readSetById(owner, a.id());
        assertEquals("2", m.get("a"));
        assertEquals("3", m.get("b"));
        svc.deleteSet(owner, a.id());
    }
    @Test void readEntryMissing() throws Exception {
        UUID owner = UuidV7.generate();
        var a = svc.createSet(owner, "s", Map.of("a", "1"));
        assertTrue(svc.readEntry(owner, a.id(), "nope").isEmpty());
        svc.deleteSet(owner, a.id());
    }
    @Test void deleteOneLeavesOthers() throws Exception {
        UUID owner = UuidV7.generate();
        var a = svc.createSet(owner, "s", Map.of("a", "1"));
        var b = svc.createSet(owner, "s", Map.of("a", "2"));
        svc.deleteSet(owner, a.id());
        assertEquals(1, svc.countSets(owner));
        assertEquals("2", svc.readSetById(owner, b.id()).get("a"));
        svc.deleteAllSets(owner);
    }
    @Test void notFoundThrows() {
        UUID owner = UuidV7.generate();
        UUID id = UuidV7.generate();
        assertThrows(NoSuchElementException.class, () -> svc.readSetById(owner, id));
    }
}
