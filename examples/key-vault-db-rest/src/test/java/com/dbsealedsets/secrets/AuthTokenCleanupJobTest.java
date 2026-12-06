package com.dbsealedsets.secrets;

import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.extension.ExtendWith;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.OffsetDateTime;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@ExtendWith(DbResetExtension.class)
@QuarkusTest
public class AuthTokenCleanupJobTest {

    @Inject AuthTokenCleanupJob job;
    @Inject EntityManager em;
    @Inject OwnerRepository owners;
    @Inject OwnerRefreshTokenRepository refreshTokens;
    @Inject RevokedTokenRepository revokedTokens;

    @BeforeEach
    @AfterEach
    @Transactional
    void reset() {
        owners.deleteAll();
        refreshTokens.deleteAll();
        revokedTokens.deleteAll();
    }

    @Test
    @Transactional
    void cleanupRemovesOnlyExpiredEntries() {
        OffsetDateTime now = OffsetDateTime.now();
        UUID ownerId = UUID.randomUUID();

        RevokedToken expiredJti = new RevokedToken();
        expiredJti.jti = "expired-jti-" + UUID.randomUUID();
        expiredJti.revokedAt = now.minusDays(2);
        expiredJti.expiresAt = now.minusDays(1);
        revokedTokens.persist(expiredJti);

        RevokedToken validJti = new RevokedToken();
        validJti.jti = "valid-jti-" + UUID.randomUUID();
        validJti.revokedAt = now.minusDays(1);
        validJti.expiresAt = now.plusDays(1);
        revokedTokens.persist(validJti);

        OwnerRefreshToken expiredRefresh = new OwnerRefreshToken();
        expiredRefresh.id = UUID.randomUUID();
        expiredRefresh.ownerId = ownerId;
        expiredRefresh.tokenHash = "a".repeat(60) + UUID.randomUUID().toString().replace("-", "").substring(0, 4);
        expiredRefresh.tokenVersion = 1;
        expiredRefresh.issuedAt = now.minusDays(2);
        expiredRefresh.expiresAt = now.minusDays(1);
        refreshTokens.persist(expiredRefresh);

        OwnerRefreshToken validRefresh = new OwnerRefreshToken();
        validRefresh.id = UUID.randomUUID();
        validRefresh.ownerId = ownerId;
        validRefresh.tokenHash = "b".repeat(60) + UUID.randomUUID().toString().replace("-", "").substring(0, 4);
        validRefresh.tokenVersion = 1;
        validRefresh.issuedAt = now.minusDays(1);
        validRefresh.expiresAt = now.plusDays(1);
        refreshTokens.persist(validRefresh);

        em.flush();

        job.cleanup();

        em.flush();
        em.clear();

        assertFalse(revokedTokens.findByIdOptional(expiredJti.jti).isPresent(),
                "expired jti should be removed");
        assertTrue(revokedTokens.findByIdOptional(validJti.jti).isPresent(),
                "valid jti should remain");
        assertFalse(refreshTokens.findByIdOptional(expiredRefresh.id).isPresent(),
                "expired refresh token should be removed");
        assertTrue(refreshTokens.findByIdOptional(validRefresh.id).isPresent(),
                "valid refresh token should remain");
    }
}