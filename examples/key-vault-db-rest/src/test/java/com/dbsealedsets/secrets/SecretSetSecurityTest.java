package com.dbsealedsets.secrets;
import com.dbsealedsets.keyvaultdb.jpa.SecretSetEntity;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.extension.ExtendWith;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import org.junit.jupiter.api.Test;
import java.util.Map;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
@ExtendWith(DbResetExtension.class)
@QuarkusTest
public class SecretSetSecurityTest {
    @Inject SecretSetService svc;
    @Inject EntityManager em;

    private String readBlob(UUID id) {
        return em.find(SecretSetEntity.class, id).getEncryptedBlob();
    }
    private void writeBlob(UUID id, String blob) {
        SecretSetEntity entity = em.find(SecretSetEntity.class, id);
        entity.setEncryptedBlob(blob);
        em.flush();
    }

    @Test @Transactional void crossOwnerCannotRead() throws Exception {
        UUID ownerA = UuidV7.generate();
        UUID ownerB = UuidV7.generate();
        var a = svc.createSet(ownerA, "s", Map.of("secret", "value"));
        assertThrows(Exception.class, () -> svc.readSetById(ownerB, a.id()));
        svc.deleteSet(ownerA, a.id());
    }
    @Test @Transactional void tamperedCiphertextFails() throws Exception {
        UUID owner = UuidV7.generate();
        var a = svc.createSet(owner, "s", Map.of("secret", "value"));
        String blob = readBlob(a.id());
        writeBlob(a.id(), blob.substring(0, blob.length() - 4) + "AAAA");
        // The JPA persistence context still holds the untampered entity; detach it so
        // the next read hits the database and actually verifies the AEAD tag.
        em.clear();
        assertThrows(Exception.class, () -> svc.readSetById(owner, a.id()));
        svc.deleteSet(owner, a.id());
    }
    @Test @Transactional void aadBindingPreventsSwap() throws Exception {
        UUID owner = UuidV7.generate();
        var a = svc.createSet(owner, "s1", Map.of("k", "v1"));
        var b = svc.createSet(owner, "s2", Map.of("k", "v2"));
        String blobA = readBlob(a.id());
        String blobB = readBlob(b.id());
        writeBlob(a.id(), blobB);
        writeBlob(b.id(), blobA);
        em.clear();
        assertThrows(Exception.class, () -> svc.readSetById(owner, a.id()));
        svc.deleteAllSets(owner);
    }
}
