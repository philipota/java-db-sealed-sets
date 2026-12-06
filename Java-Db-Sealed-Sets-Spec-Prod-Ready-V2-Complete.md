# SPEC COMPLÈTE — java-db-sealed-sets : du POC au POC « prod-ready »

> **Destinataire :** agent AI de code (ou développeur) qui modifie le projet existant.
> **Version de la spec :** v2 — complète, avec rotation + Secret K8s à 2 clés.
> **Langue :** code et commentaires en anglais. Messages d'erreur en anglais. README en français.
> **Règle d'or :** ne jamais casser ce qui marche. Chaque tâche se termine par `./mvnw -q test` vert + `OpenApiTest` vert. Si un test existant casse, la tâche n'est pas finie.

---

## 1. Contexte et point de départ

### 1.1. Projet existant — état actuel (NE PAS régresser)

| Élément | État actuel |
|---|---|
| Nom | `java-db-sealed-sets`, artifact Maven `java-db-sealed-sets` |
| Stack | Java 17, Quarkus 3.15.3, Hibernate ORM Panache, Jackson, JUnit 5, REST Assured |
| Crypto | Tink Java **1.24.0** (`com.google.crypto.tink:tink:1.24.0`), classes `Aead` + `subtle.AesGcmJce` UNIQUEMENT. Interdits : `KeysetHandle`, `AesGcmKey`, BouncyCastle, JCE direct, crypto maison |
| Modèle | Une ligne DB = un set chiffré entier. Un owner → N sets. Identité = `id` (UUID) UNIQUEMENT. `name` = libellé, **SANS contrainte UNIQUE** |
| Chiffrement | AES-256-GCM, AAD = `owner + ":" + id` en UTF-8, blob = Base64(IV 12o + ciphertext + tag 16o) |
| Master key | 32 octets, Secret K8s monté en volume (`/secrets/master-key.bin` ou `.b64`), jamais en env/git en prod. Fallback dev : `dev-master-key.b64` (classpath, DEV UNIQUEMENT) |
| DB supportées | PostgreSQL, MariaDB, MSSQL (driver MIT, serveur propriétaire), SQLite. Migrations via `DbMigrationRunner` maison (Apache-2.0, ce repo) |
| Migrations existantes | `V1__create_secret_sets.sql` (table `secret_sets` + index, SANS UNIQUE), `V2__drop_unique_owner_name.sql` (nettoyage anciennes bases) |
| API existante | `POST /api/owners/{owner}/secret-sets?name=`, `POST .../bulk`, `GET ...`, `GET .../count`, `GET .../{id}`, `GET .../{id}/entries/{key}`, `PUT .../{id}`, `PUT .../{id}/entries/{key}` (upsert), `DELETE .../{id}`, `DELETE ...` (tout) |
| Swagger | `quarkus-smallrye-openapi`, UI `/q/swagger-ui`, JSON `/q/openapi`, YAML `/q/openapi.yaml`, `quarkus.swagger-ui.always-include=true` (POC only) |
| Tests existants | `SecretSetServiceTest.crudEncryptedSet`, `OpenApiTest` |

### 1.2. Définition de « prod-ready » pour CE projet

« Prod-ready » ne veut **pas** dire : déployable demain en production réelle avec des vrais secrets.
« Prod-ready » veut dire : **un POC dont tous les trous bloquants pour la prod sont fermés, démontrés par des tests, et dont les limites résiduelles sont documentées explicitement**.

À la fin, le projet DOIT avoir :
1. Authentification + autorisation (personne ne lit les sets d'un autre owner)
2. Rotation de clé v1 → v2 fonctionnelle, testée, réversible en cas d'échec à mi-chemin, avec **2 clés dans le même Secret K8s** (§4)
3. CRUD complet (y compris suppression d'une entrée)
4. Gestion d'erreurs HTTP propre (404 / 400 / 401 / 403 / 409 / 500, jamais de stacktrace)
5. Audit de chaque opération sensible
6. Validation d'entrées stricte
7. Pagination sur les listes
8. Observabilité minimale (health, métriques, logs structurés sans secrets)
9. Durcissement : clé de dev interdite en prod, Swagger UI désactivé en prod, secrets jamais loggés
10. CI + documentation à jour (README, Swagger, LIMITES connues)

Si l'un de ces 10 points manque, le projet n'est **pas** prod-ready au sens de cette spec.

### 1.3. Contraintes non négociables

1. **OSS uniquement.** Aucune dépendance non-OSI. Interdits : Flyway Community (EULA Redgate), Liquibase ≥ 5.x Community (FSL), toute lib à licence propriétaire / source-available. Chaque nouvelle dépendance dans `LICENSES.md` avec licence + URL.
2. **Tink 1.24.0 épinglé.** Ne pas upgrader sans raison documentée. Ne pas utiliser d'autre lib crypto.
3. **Master key jamais en variable d'environnement en prod, jamais dans git.** Volume K8s uniquement. Refuser de démarrer en profil `prod` sans volume monté.
4. **Jamais de secret en clair** dans logs, réponses d'erreur, métriques, audit, Swagger. Exemples Swagger = valeurs factices (`passA`, `sk_...`).
5. **Pas de breaking change silencieux.** Routes existantes gardent chemin / méthode / sémantique. Ajouts = nouvelles routes ou champs optionnels. Seule exception autorisée et documentée : pagination §5.2.
6. **Migrations additives.** Ne jamais modifier `V1` ou `V2`. Toute évolution = nouveau `V3__...`, `V4__...`, idempotent (`IF NOT EXISTS`), testé sur les 4 DB ou décliné par DB.
7. **Pas de secret réaliste dans les tests.** Valeurs évidentes (`passA`, `test-...`).
8. **Aucun `System.out.println`, aucun `e.printStackTrace()`.** Logs via `org.jboss.logging.Logger` ou SLF4J uniquement.

---

## 2. Architecture cible

```
Client (Swagger UI / curl / appelant)
  │  HTTP + Bearer token (JWT, §3)
  ▼
SecretSetResource (JAX-RS + OpenAPI)      ← validation HTTP, mapping erreurs → status
  │  appelle
  ▼
SecretSetService (transactionnel)          ← règles métier, chiffrement/déchiffrement, audit
  │  utilise
  ├── TinkAeadProducer → Aead current (v2) + Aead previous (v1, nullable)  ← §4
  ├── SecretSetRepository (Panache)                ← requêtes, TOUJOURS filtrées par owner
  ├── KeyRotationService                             ← rotation v1→v2, §4
  ├── AuditService + AuditLog                        ← §7
  └── DbMigrationRunner                            ← V1..Vn au démarrage
  ▼
DB (PostgreSQL / MariaDB / MSSQL / SQLite) — secret_sets + audit_log + schema_migrations
```

### 2.1. Nouveaux composants (noms exacts imposés)

| Fichier | Rôle |
|---|---|
| `SecurityConfig.java` / `AuthFilter.java` | Filtre JAX-RS : extrait Bearer, valide JWT, injecte `ownerId` authentifié, refuse si absent/invalide. §3 |
| `CurrentOwner.java` / `OwnerPrincipal.java` | Objet request-scoped : `ownerId` authentifié + `roles`. Jamais `null` après le filtre |
| `KeyRotationService.java` | Rotation v1→v2. Méthodes imposées : `rotationStatus(UUID)`, `rotateOwnerSets(UUID)`, `rotateAllSets()` |
| `AuditService.java` + `AuditLog.java` | Journalisation §7. Méthode : `record(action, ownerId, setId, keyName, success, detail)` — `detail` JAMAIS de secret |
| `ErrorMapper.java` + `ApiError.java` | Mapping exceptions → HTTP §6. `ApiError = {error, message, requestId}` |
| `ValidationUtil.java` (+ Bean Validation) | Validation §8 |
| `RotationResource.java` | Endpoints rotation §4.5 |
| `AuditResource.java` (admin) | Lecture audit, rôle `admin` §7.3 |

### 2.2. Fichiers à modifier (liste fermée)

- `pom.xml` : ajouter `quarkus-smallrye-jwt`, `quarkus-micrometer`, `quarkus-hibernate-validator` si absent. Ne retirer aucune dépendance existante.
- `SecretSetResource.java` : auth, pagination, `DELETE /entries/{key}`, erreurs, OpenAPI.
- `SecretSetService.java` : pagination, `deleteEntry`, audit, validation, lecture multi-clés.
- `TinkAeadProducer.java` : supporter 2 clés (courante + précédente) §4.2.
- `application.properties` : profils `dev` / `prod`, JWT, Swagger, limites §8, §9, §10.
- `db/migration/<db>/V3__*.sql`, `V4__*.sql` si besoin : `audit_log`, index.
- `k8s/deployment.yaml` + `k8s/secret.yaml` : **1 Secret, 2 clés** (§4.3), probes, resources, `readOnlyRootFilesystem` si possible.
- `README.md`, `LICENSES.md`, `LIMITES.md` (nouveau), `SECURITY.md` (nouveau).
- Tests : un fichier par nouvelle fonctionnalité §12.

---

## 3. Authentification + autorisation (PRIORITÉ 1)

### 3.1. Choix technique

- **Quarkus SmallRye JWT** (`quarkus-smallrye-jwt`). Ne PAS inventer un système de tokens maison. Si l'agent choisit OIDC, il doit justifier + fournir `docker-compose` Keycloak de test — sinon JWT.

### 3.2. Contrat JWT

- Header : `Authorization: Bearer <jwt>`
- Algorithme : `RS256` UNIQUEMENT. Interdits : `HS256` avec secret en clair dans le repo, `none`, `alg` non vérifié.
- Clés : paire RSA générée hors repo. En `dev`, script `scripts/gen-dev-keys.sh` → `src/main/resources/dev-public-key.pem` + `dev-private-key.pem` (dev only). En `prod`, clé publique depuis Secret K8s monté en volume (`/secrets/jwt-public-key.pem`).
- Claims requis (tous obligatoires, sinon 401) :
  - `sub` = ownerId (UUID, format validé)
  - `exp` = expiration, vérifiée par la lib
  - `iss` = émetteur attendu (`mp.jwt.verify.issuer`)
  - `aud` = audience attendue si configurée (`mp.jwt.verify.audiences`)
- Claim optionnel : `groups` / `roles`. Rôle `admin` requis pour : lecture audit, rotation globale, `DELETE` all.
- Durée : access token ≤ 15 min recommandé. Refresh token : hors périmètre, dans `LIMITES.md`.

### 3.3. Règles d'autorisation

| Règle | Comportement |
|---|---|
| Pas de header `Authorization` | `401 {"error":"unauthorized","message":"Missing or invalid Authorization header"}`. Aucun accès à `/api/**` |
| Token invalide / expiré / mauvaise signature / mauvais `iss` | `401`, même format. Ne jamais renvoyer la raison crypto exacte |
| Token valide mais `ownerId` path ≠ `sub` | `403 {"error":"forbidden","message":"Owner mismatch"}`. **Règle centrale : un owner ne lit jamais les sets d'un autre owner, même s'il connaît l'UUID** |
| Token valide, `ownerId` == `sub`, ou rôle `admin` | Accès autorisé |
| `DELETE .../secret-sets` (tout) | Exige `?confirm=DELETE_ALL` sinon `400`. §5.4 |
| Audit + rotation globale | Rôle `admin` uniquement, sinon `403` |
| `/q/health`, `/q/metrics` | `/q/health` public (liveness), `/q/metrics` réservé `admin` ou réseau interne |

### 3.4. Tests d'auth — `AuthTest.java` (obligatoires)

1. Sans token → 401 sur `GET /api/owners/{owner}/secret-sets`
2. Token expiré → 401
3. Token signé par une autre clé → 401
4. Token valide owner A, path owner B → 403, **aucun set de B retourné**
5. Token valide owner A, path owner A → 200
6. Token `admin` → audit + rotation globale ; non-admin → 403
7. Token avec `sub` non-UUID → 401 (pas 500)

Génération tokens de test : utilitaire qui signe avec la clé privée de dev. Utiliser `io.smallrye.jwt.build.Jwt` si disponible, sinon génération manuelle avec lib de test. Ne jamais committer de token réel.

---

## 4. Rotation de clé v1 → v2 (PRIORITÉ 2) — avec 2 clés dans le même Secret K8s

### 4.1. Principe — DÉCISION VERROUILLÉE

**UN seul Secret K8s, DEUX clés dedans pendant la rotation, UNE seule clé en temps normal.**

```
Secret K8s "master-keys"
├── master-key-v1.bin  → ancienne clé (previous, lecture seule)
└── master-key-v2.bin  → nouvelle clé (current, écriture)
```

- **Pourquoi un seul Secret et pas deux Secrets ?** Atomicité. Les deux clés arrivent en même temps au pod. Avec deux Secrets séparés, un pod peut avoir la v2 mais pas la v1 → lectures v1 en 409.
- **Pourquoi versionner les noms (`v1`, `v2`) et ne jamais écraser `master-key.bin` ?** Traçabilité. On sait toujours quelle clé correspond à quel `key_version` en base. On peut revenir en arrière si la rotation échoue.
- **Pourquoi garder l'ancienne clé pendant la rotation ?** Si on la supprime avant d'avoir tout re-chiffré, les sets restants en v1 sont perdus. C'est l'erreur classique.
- À tout moment, deux clés peuvent être actives : `current` (v2, chiffre) et `previous` (v1, déchiffre les anciens sets).
- Un set est « à jour » si `key_version == version courante`. Sinon il doit être re-chiffré.
- Rotation **par owner** (normale) ou **globale** (admin, par batch). Jamais de rotation « tout en une transaction géante ».

Cycle de vie :

| Étape | Contenu du Secret | État |
|---|---|---|
| Normal, avant rotation | `v1` seul | Tout en v1 |
| Pendant rotation | `v1` + `v2` | Lectures v1+v2 OK, écritures en v2 |
| Après rotation | `v2` seul | Tout en v2, v1 révoquée |
| Prochaine rotation | `v2` + `v3` | Et ainsi de suite |

### 4.2. Configuration des clés

```properties
# application.properties
secrets.master-key.current-path=/secrets/master-key-v2.bin
secrets.master-key.previous-path=/secrets/master-key-v1.bin
secrets.master-key.require-volume=true   # prod uniquement

# dev (fichiers .b64, classpath ou /secrets)
%dev.secrets.master-key.current-path=/secrets/master-key-v2.b64
%dev.secrets.master-key.previous-path=/secrets/master-key-v1.b64
```

- `TinkAeadProducer` expose **deux** `Aead` : `currentAead()` (v2) et `previousAead()` (v1, nullable si pas de rotation).
- Si `previous` est absent et qu'un set `key_version=1` est lu alors que la version courante est 2 → `409` explicite « set requires previous key », pas un déchiffrement silencieux.
- Refuser de démarrer en `prod` si `current` est absent ou ne fait pas 32 octets. Message clair, sans afficher la clé.

### 4.3. Secret K8s à 2 clés — YAML imposé

```yaml
# k8s/secret.yaml — NE JAMAIS COMMITTER LES VRAIES VALEURS base64
# Générer hors repo, voir §4.7
apiVersion: v1
kind: Secret
metadata:
  name: master-keys
  namespace: secrets
type: Opaque
data:
  master-key-v1.bin: <base64-v1-32-octets>
  master-key-v2.bin: <base64-v2-32-octets>
---
# k8s/deployment.yaml (extrait)
spec:
  template:
    spec:
      containers:
        - name: java-db-sealed-sets
          volumeMounts:
            - name: master-keys
              mountPath: /secrets
              readOnly: true
      volumes:
        - name: master-keys
          secret:
            secretName: master-keys
            defaultMode: 0400   # lecture seule, owner uniquement
```

Règles :
- `defaultMode: 0400` obligatoire, déjà présent, à conserver.
- `readOnly: true` sur le mount.
- `runAsNonRoot: true` dans le pod.
- Ne jamais mettre les clés en `stringData` en clair dans un YAML commité.
- Génération hors repo :
  ```bash
  head -c 32 /dev/urandom > master-key-v2.bin
  kubectl create secret generic master-keys \
    --from-file=master-key-v1.bin=./old-key.bin \
    --from-file=master-key-v2.bin=./master-key-v2.bin \
    -n secrets
  ```
- Le YAML avec les clés ne doit exister que dans le cluster, jamais dans git. Dans le repo, fournir un `k8s/secret.yaml.example` avec des placeholders `<base64-...>` et un commentaire « ne pas committer les vraies valeurs ».

### 4.4. Algorithme de rotation d'un set (atomique par set)

Pour chaque set, dans **une transaction par set** :

```
1. SELECT set WHERE id=? AND owner=? FOR UPDATE
2. SI set.key_version == currentVersion → SKIP (idempotence)
3. plaintext = decrypt(set.encryptedBlob, AAD(owner,id), key=keyFor(set.key_version))
4. newBlob   = encrypt(plaintext, AAD(owner,id), key=currentKey)
5. UPDATE set SET encrypted_blob=newBlob, key_version=currentVersion, updated_at=now()
6. COMMIT
7. AUDIT record("ROTATE", owner, setId, null, success=true, detail="v{old}->v{new}")
```

- **Idempotence :** relancer 2 fois → 2e fois `rotated=0, skipped=N`, pas de corruption, pas d'échec.
- **Échec à mi-chemin :** si set N+1 échoue, sets 1..N restent tournés (pas de rollback global), erreur loggée + auditée, réponse `rotated`, `skipped`, `failed` + `failedIds` (max 100, sinon `failedCount` seul).
- **Concurrence :** deux rotations concurrentes sur le même set ne doivent pas corrompre (verrou `FOR UPDATE` + re-lecture de `key_version` après verrou).
- **Ne jamais logger le plaintext.** Jamais. Même en `DEBUG`. La rotation est le moment où tous les secrets passent en mémoire.

### 4.5. Lecture pendant la rotation

- `readSetById` choisit la clé selon `set.key_version` : `v1 → previous`, `v2 → current`, version inconnue → `409`.
- **Pas de re-chiffrement paresseux à la lecture (pas de read-repair).** Une lecture ne modifie pas le set. Rotation explicite via endpoint. Justification : une lecture ne doit jamais échouer à cause d'une écriture, et l'audit reste lisible.

### 4.6. Endpoints de rotation

| Méthode / chemin | Rôle | Réponse |
|---|---|---|
| `GET /api/owners/{owner}/secret-sets/rotation/status` | owner ou admin | `200 {"currentVersion":2,"total":N,"upToDate":X,"needsRotation":Y}` |
| `POST /api/owners/{owner}/secret-sets/rotation` | owner ou admin | `200 {"rotated":R,"skipped":S,"failed":F,"failedIds":[...]}` |
| `POST /api/admin/rotation` | admin | Même format + `ownersProcessed` |
| `GET /api/admin/rotation` | admin | `200 {"currentVersion":2,"total":N,"upToDate":X,"needsRotation":Y}` |

Auth obligatoire §3. Rotation par owner : owner authentifié ou admin. Globale : admin uniquement.

### 4.7. Batch

- `ROTATION_BATCH_SIZE = 100`, configurable `secrets.rotation.batch-size`, défaut 100.
- Entre deux batchs, commit + pause configurable `secrets.rotation.batch-delay-ms`, défaut 0.
- Endpoint **synchrone** pour le POC. Rotation asynchrone (job / file) = hors périmètre, dans `LIMITES.md`.

### 4.8. Runbook de rotation (à mettre dans README + SECURITY.md)

**Rotation planifiée (pas de fuite) :**
1. Générer v2 hors cluster : `head -c 32 /dev/urandom > master-key-v2.bin`
2. Mettre à jour le Secret : `kubectl create secret generic master-keys --from-file=v1 --from-file=v2` (ou `kubectl apply` avec les 2 clés)
3. Redéployer : l'app démarre avec `current=v2`, `previous=v1`. Lectures v1 continuent de marcher. Rien n'est cassé.
4. Lancer la rotation : `POST /api/admin/rotation`
5. Vérifier : `GET /api/admin/rotation` → `needsRotation == 0`, relire un échantillon de sets.
6. Retirer v1 du Secret, redéployer (app avec `previous=null`).
7. Détruire v1 hors cluster. Ne pas la garder « au cas où ».

**Rotation d'urgence (fuite de clé) :**
1. Générer v2 immédiatement, hors cluster.
2. Déployer v2 en `current`, v1 (fuitée) en `previous` — l'app continue de servir les lectures v1. **Contre-intuitif mais obligatoire : si on supprime la clé fuitée tout de suite, on perd les données. La fuite est déjà faite, la priorité c'est de ne pas perdre les sets.**
3. Lancer la rotation globale.
4. Vérifier `needsRotation == 0` + relire un échantillon.
5. Retirer v1 du Secret + redéployer.
6. Révoquer / détruire v1 partout (CI, backups, postes dev).
7. Auditer : qui a lu quoi entre la fuite et la rotation (`audit_log`, action `READ_SET`).

**Règle de sécurité :** on ne retire l'ancienne clé que quand `needsRotation == 0` partout. Sinon perte de données.

### 4.9. Tests de rotation — `KeyRotationTest.java` (obligatoires)

1. Créer 3 sets en v1, passer en v2, `POST rotation` → `rotated=3`, relire les 3 → valeurs identiques, `key_version=2`
2. Relancer `POST rotation` → `rotated=0, skipped=3`
3. Set déjà en v2 + set en v1 mélangés → seuls les v1 sont tournés
4. Lecture d'un set v1 **avant** rotation, avec clé `previous` présente → 200, valeur correcte
5. Lecture d'un set v1 **sans** clé `previous` → 409 explicite, pas 500
6. Échec simulé sur un set (corrompre un blob en base) → les autres tournent quand même, `failed=1`, `failedIds` contient l'id
7. Rotation par un non-owner → 403 ; rotation globale par non-admin → 403
8. `GET rotation/status` → compteurs cohérents (`total == upToDate + needsRotation`)
9. Secret K8s à 2 clés : test de config — l'app démarre avec les 2 fichiers présents, `current` + `previous` chargés, 32 octets chacun

---

## 5. CRUD complet + pagination + validation

### 5.1. Suppression d'une entrée (PRIORITÉ 3)

- Méthode service : `deleteEntry(UUID owner, UUID id, String key) → boolean` (true si la clé existait, false sinon).
- Algorithme : `SELECT FOR UPDATE` → déchiffre → `map.remove(key)` → si map vide, **le set reste, avec une map vide `{}`** (ne pas supprimer le set silencieusement). Re-chiffre → sauvegarde → audit `DELETE_ENTRY`.
- Route : `DELETE /api/owners/{owner}/secret-sets/{id}/entries/{key}` → `200 {"status":"deleted","existed":true|false}`. Set inexistant → 404 §6.
- Swagger : `@Operation(summary="DELETE - Delete one entry of a set, by id + key")`, exemple `key=toto`.
- Test : créer `{a:1, toto:2}`, `deleteEntry(toto)` → relire → `{a:1}` ; `deleteEntry(toto)` à nouveau → `existed=false`, pas d'erreur.

### 5.2. Pagination

- `GET /api/owners/{owner}/secret-sets` accepte :
  - `?page=0` (défaut 0, ≥ 0 sinon 400)
  - `?size=20` (défaut 20, min 1, max 100, sinon 400)
  - `?name=db-prod` (filtre optionnel)
  - `?sort=name,asc` ou `?sort=createdAt,desc` (défaut `createdAt,desc`). Champs autorisés : `name`, `createdAt`, `updatedAt`. Tout autre champ → 400.
- Réponse paginée (format imposé, **breaking change autorisé ici**, à documenter dans README comme breaking change v1 → v2) :
  ```json
  { "items": [ {"id":"...","name":"db-prod","keyVersion":2} ],
    "page": 0, "size": 20, "total": 137, "totalPages": 7,
    "hasNext": true, "hasPrevious": false }
  ```
- Implémentation : `PanacheQuery.page(Page.of(page, size))`, `count()` séparé. Ne jamais charger tous les sets en mémoire pour paginer.
- Tests : 25 sets, `page=0&size=10` → 10 items, `total=25`, `totalPages=3` ; `page=2&size=10` → 5 items ; `size=101` → 400 ; `page=-1` → 400 ; `sort=toto` → 400.

### 5.3. Validation des entrées

| Champ | Règle | Erreur |
|---|---|---|
| `ownerId` (path) | UUID valide | 400 si mal formé |
| `id` (path) | UUID valide | 400 |
| `name` (query) | 1..255 caractères, pas de contrôle, pas de chaîne vide après `trim()` | 400 |
| Clé d'entrée | 1..128 caractères, regex `^[A-Za-z0-9][A-Za-z0-9._-]{0,127}$`. Interdits : vide, espace, `/`, `\`, `..` | 400 |
| Valeur d'entrée | Chaîne, 0..65536 caractères (64 KiB). `null` interdit en `PUT /entries` (utiliser `DELETE`) | 400 |
| Set entier | Map, 1..1000 entrées, chaque clé/valeur selon règles, taille JSON totale ≤ 1 MiB (`secrets.max-set-bytes`, défaut 1048576) | 400 |
| Bulk | Max 100 sets par appel (`secrets.max-bulk-sets=100`) | 400 si dépassé |

- Validation : Bean Validation (`@Valid`, `@NotNull`, `@Size`, `@Pattern`) sur DTO + validation manuelle dans le service. **Les deux** doivent être présentes.
- Messages : précis, sans jamais inclure la valeur du secret. Ex : `{"error":"validation","message":"key must match ^[A-Za-z0-9][A-Za-z0-9._-]{0,127}$"}`.

### 5.4. Protections supplémentaires

- `DELETE` all : exige `?confirm=DELETE_ALL` + owner/admin, sinon `400 {"error":"validation","message":"Missing ?confirm=DELETE_ALL"}`. Auditer même si `confirm` manque.
- `POST /bulk` : limite 100 sets, transaction par set, réponse partielle `{created:[...], failed:[...]}` si certains échouent.
- Rate limiting : hors périmètre (gateway), dans `LIMITES.md`. Ne pas inventer un rate limiter maison.

---

## 6. Gestion d'erreurs HTTP

### 6.1. Format unique

```json
{ "error": "not_found", "message": "Set not found: <id>", "requestId": "abc-123" }
```

- `error` : code machine, snake_case, parmi §6.2. Jamais de message Java brut.
- `message` : lisible, sans secret, sans stacktrace, sans nom de classe interne, sans SQL.
- `requestId` : UUID généré par requête (filtre), présent dans la réponse **et** dans les logs.
- `Content-Type: application/json` toujours, même en erreur.

### 6.2. Mapping

| Exception / cas | HTTP | `error` |
|---|---|---|
| Set introuvable | 404 | `not_found` |
| Clé d'entrée introuvable sur `GET /entries/{key}` | 404 | `not_found` |
| Validation (Bean Validation, règles §5.3) | 400 | `validation` |
| JSON mal formé | 400 | `validation` |
| UUID mal formé | 400 | `validation` |
| Pas de token / token invalide / expiré | 401 | `unauthorized` |
| Owner mismatch, rôle insuffisant | 403 | `forbidden` |
| Version de clé inconnue / clé `previous` manquante | 409 | `key_version_unsupported` |
| Conflit d'écriture / verrou (retry épuisé) | 409 | `conflict` |
| Toute autre exception | 500 | `internal` (message générique, détail en log) |

- Interdit : page HTML d'erreur ou stacktrace. Tester chaque cas dans `ErrorHandlingTest.java`.
- `requestId` généré même quand l'exception survient avant le filtre d'auth (filtre `requestId` en premier).

---

## 7. Audit (PRIORITÉ 4)

### 7.1. Table `audit_log` (migration V3, tous les DB)

```sql
-- V3__create_audit_log.sql (décliner par DB)
CREATE TABLE IF NOT EXISTS audit_log (
  id UUID / CHAR(36) / TEXT PRIMARY KEY,
  occurred_at TIMESTAMPTZ / TIMESTAMP NOT NULL DEFAULT now(),
  actor_owner_id UUID / CHAR(36) / TEXT NOT NULL,
  target_owner_id UUID / CHAR(36) / TEXT NOT NULL,
  set_id UUID / CHAR(36) / TEXT,
  action VARCHAR(64) NOT NULL,
  key_name VARCHAR(128),
  success BOOLEAN NOT NULL,
  detail VARCHAR(1024)
);
CREATE INDEX IF NOT EXISTS idx_audit_actor ON audit_log(actor_owner_id, occurred_at);
CREATE INDEX IF NOT EXISTS idx_audit_target ON audit_log(target_owner_id, occurred_at);
CREATE INDEX IF NOT EXISTS idx_audit_set ON audit_log(set_id);
```

### 7.2. Actions à auditer (toutes, sans exception)

`CREATE_SET`, `CREATE_SETS_BULK`, `READ_SET`, `READ_ENTRY`, `LIST_SETS`, `UPDATE_SET`, `UPDATE_ENTRY`, `DELETE_ENTRY`, `DELETE_SET`, `DELETE_ALL_SETS`, `ROTATE_SET`, `ROTATE_OWNER`, `ROTATE_ALL`, `AUTH_FAILED`, `FORBIDDEN`.

- `READ_SET` / `READ_ENTRY` / `LIST_SETS` : auditer aussi les lectures.
- `AUTH_FAILED` / `FORBIDDEN` : auditer même quand l'owner est inconnu (`actor_owner_id` = `00000000-...`, `detail` = raison générique, jamais le token).
- Échec d'audit ≠ échec de l'opération : si l'écriture d'audit échoue, log `ERROR` + continuer. Ne jamais faire échouer une lecture parce que l'audit a échoué.

### 7.3. Lecture de l'audit

- `GET /api/admin/audit?owner={owner}&action=READ_SET&page=0&size=20` → format paginé §5.2, `admin` uniquement, sinon 403.
- `GET /api/owners/{owner}/audit?page=0&size=20` → un owner lit son audit, sinon 403.
- Swagger : documenter, mention « admin only ».

### 7.4. Rétention

- `secrets.audit.retention-days` (défaut 90).
- Endpoint admin `POST /api/admin/audit/purge` : `DELETE FROM audit_log WHERE occurred_at < now() - retention`. Scheduler Quarkus (`@Scheduled`) = bonus, pas obligation.
- Documenter dans `LIMITES.md` que l'audit en base ne remplace pas un SIEM.

---

## 8. Observabilité

### 8.1. Health

- `/q/health/live` : liveness → 200.
- `/q/health/ready` : readiness → 200 **seulement si** : DB joignable (`SELECT 1`), master key `current` chargée (32 octets), migrations appliquées. Sinon 503 avec détail (sans secret).
- Test : `HealthTest.java` — `/q/health/ready` → 200 en test ; DB coupée → 503 (si faisable sans Docker, sinon test unitaire du check).

### 8.2. Métriques

- `quarkus-micrometer` + `/q/metrics` (réservé admin / réseau interne).
- Compteurs obligatoires :
  - `sealed_sets_operations_total{action,success}`
  - `sealed_sets_rotation_total{success}`
  - `sealed_sets_decrypt_errors_total`
  - `sealed_sets_audit_errors_total`
- Timer : `sealed_sets_operation_duration_seconds{action}`.
- Ne jamais mettre de secret, d'`ownerId` ou de `setId` en label de métrique.

### 8.3. Logs structurés

- Une ligne par requête, JSON ou `key=value`, avec `requestId`, `actorOwner`, `action`, `setId`, `durationMs`, `status`, `success`. **Jamais** : valeur de secret, plaintext, clé, token, mot de passe.
- Niveaux : `INFO` succès, `WARN` 4xx, `ERROR` 5xx + échecs d'audit + échecs de déchiffrement.
- Test : créer un set avec une valeur `UNIQUE_SENTINEL_12345`, vérifier qu'elle n'apparaît dans aucun log capturé.

---

## 9. Durcissement sécurité (checklist bloquante)

| # | Règle | Vérification |
|---|---|---|
| S1 | Profil `prod` : refuser de démarrer si `dev-master-key.b64` est la seule clé, ou si `require-volume=true` et volume absent | `ProdProfileTest` : démarrage `prod` sans volume → échec, message clair |
| S2 | Profil `prod` : `quarkus.swagger-ui.always-include=false`. Swagger UI **ne doit pas** être servi en prod. `/q/openapi` en prod : désactivé ou réservé admin (choisir, documenter) | En `prod`, `GET /q/swagger-ui` → 404 |
| S3 | Aucun secret dans logs / erreurs / métriques / audit | Test sentinel §8.3 |
| S4 | Headers : `X-Content-Type-Options: nosniff`, `X-Frame-Options: DENY`, `Content-Security-Policy: default-src 'self'` | Vérifier headers sur `/q/health` + route API |
| S5 | CORS : désactivé par défaut. Si activé pour Swagger local, restreindre à `http://localhost:8080` en dev uniquement | `quarkus.http.cors` dans `application.properties` |
| S6 | Timeouts DB + HTTP : `max-size`, `acquisition-timeout`, `read-timeout` configurés | Config présente |
| S7 | `readOnlyRootFilesystem` + `runAsNonRoot` dans `deployment.yaml`, `resources.requests/limits` définis | YAML vérifié |
| S8 | Secrets K8s : `defaultMode: 0400`, **1 Secret, 2 clés pendant rotation** (§4.3) | YAML vérifié |
| S9 | Dépendances : `mvn dependency:tree` sans vulnérabilité critique connue — sinon noter dans `LIMITES.md` | `LIMITES.md` |
| S10 | Aucun `TODO` / `FIXME` / code mort. Chaque `TODO` restant dans `LIMITES.md` avec raison | `grep -r TODO` vide dans `src/` |

---

## 10. Configuration par profils

```properties
# --- commun ---
quarkus.datasource.db-kind=postgresql
quarkus.hibernate-orm.database.generation=none
secrets.master-key.current-path=/secrets/master-key-v2.bin
secrets.master-key.previous-path=/secrets/master-key-v1.bin
secrets.rotation.batch-size=100
secrets.rotation.batch-delay-ms=0
secrets.max-set-bytes=1048576
secrets.max-bulk-sets=100
secrets.audit.retention-days=90

# --- dev ---
%dev.quarkus.datasource.jdbc.url=jdbc:postgresql://localhost:5432/secrets
%dev.secrets.master-key.current-path=/secrets/master-key-v2.b64
%dev.secrets.master-key.previous-path=/secrets/master-key-v1.b64
%dev.quarkus.swagger-ui.always-include=true
%dev.mp.jwt.verify.publickey.location=dev-public-key.pem
%dev.mp.jwt.verify.issuer=java-db-sealed-sets-dev

# --- prod ---
%prod.quarkus.swagger-ui.always-include=false
%prod.secrets.master-key.require-volume=true
%prod.mp.jwt.verify.publickey.location=/secrets/jwt-public-key.pem
%prod.mp.jwt.verify.issuer=java-db-sealed-sets
%prod.quarkus.http.cors=false
```

- Aucune valeur `prod` ne doit pointer vers un fichier de dev.
- Fournir `scripts/gen-dev-keys.sh` (clés dev) et `scripts/gen-prod-keys.sh` (clés prod **hors repo**, dans un dossier fourni en argument, jamais dans le repo).
- Fournir `scripts/rotate-keys.sh` (optionnel mais recommandé) : génère v(N+1), met à jour le Secret K8s avec les 2 clés, vérifie que le Secret contient bien les 2 entrées.

---

## 11. Documentation à livrer

| Fichier | Contenu imposé |
|---|---|
| `README.md` | Nom `java-db-sealed-sets`, quickstart, parcours Swagger complet (créer → lire → upsert `toto` → supprimer entrée → rotation → audit), profils dev/prod, comment générer les clés, comment lancer les tests, breaking changes (pagination §5.2, auth §3), runbook rotation §4.8 |
| `LIMITES.md` (nouveau) | Liste honnête : pas de rate limiting, pas de refresh token, pas d'envelope encryption (DEK par set), pas de rotation asynchrone, pas de SIEM, pas de multi-région, pas de HSM, pas de backup chiffré automatisé, auth JWT seulement (pas OIDC), audit en base seulement. Chaque limite = 1 ligne + « ce qu'il faudrait pour la lever » |
| `LICENSES.md` | Chaque nouvelle dépendance, licence + URL. Vérifier `mvn dependency:list` |
| `SECURITY.md` (nouveau) | Comment signaler une vulnérabilité, politique de rotation, procédure fuite de clé pas à pas (§4.8) |
| Swagger (OpenAPI) | Toutes les nouvelles routes documentées (`@Operation`, `@Parameter`, `@Schema`, `@ExampleObject`), mention « admin only » / « owner or admin » / « requires ?confirm=DELETE_ALL » |
| `k8s/` | YAML à jour : **1 Secret, 2 clés** (§4.3), probes, resources, non-root, commentaires sur ce qu'il faut remplacer avant déploiement. Fournir `secret.yaml.example` (placeholders), jamais les vraies valeurs. |

---

## 12. Tests (exigences minimales)

| Fichier | Couvrir (minimum) |
|---|---|
| `AuthTest.java` | 7 cas §3.4 |
| `KeyRotationTest.java` | 9 cas §4.9 |
| `DeleteEntryTest.java` | §5.1 : suppression existante, absente (`existed=false`), set vide, 404 set inconnu |
| `PaginationTest.java` | §5.2 : 25 sets, pages, `size=101` → 400, `sort` invalide → 400, filtre `name` |
| `ValidationTest.java` | §5.3 : chaque règle, un cas valide + un cas invalide, HTTP **et** service |
| `ErrorHandlingTest.java` | §6.2 : chaque mapping, format `ApiError`, pas de stacktrace, `requestId` présent |
| `AuditTest.java` | Chaque action §7.2 journalisée, lecture admin + owner, 403 non-admin, purge |
| `ProdHardeningTest.java` | §9 : démarrage prod sans volume → échec, Swagger UI 404 en prod, headers, sentinel absent des logs |
| `HealthTest.java` | §8.1 : `/q/health/live` + `/q/health/ready` → 200, DB coupée → 503 (si faisable) |
| `SecretSetServiceTest.java` (existant) | Garder vert, ajouter cas `toto` (upsert + deleteEntry) |

- Chaque test indépendant (pas d'ordre, pas de données partagées), `ownerId` aléatoire par test (`UUID.randomUUID()`), nettoyage en `@AfterEach` si besoin.
- Couverture : viser ≥ 80 % sur `SecretSetService`, `KeyRotationService`, `AuditService`, `ErrorMapper`.

---

## 13. Ordre d'exécution recommandé

| Étape | Tâches | Critère de sortie |
|---|---|---|
| **Étape 0** | Lire le code, lancer `./mvnw -q test`, noter la baseline | Baseline connue, commit « baseline » |
| **Étape 1** | §6 Erreurs + §5.1 DeleteEntry + §5.3 Validation | `ErrorHandlingTest` + `DeleteEntryTest` + `ValidationTest` verts |
| **Étape 2** | §5.2 Pagination | `PaginationTest` vert, README breaking change documenté |
| **Étape 3** | §3 Auth (JWT) | `AuthTest` vert, toutes les routes exigent un token, Swagger documente le Bearer |
| **Étape 4** | §4 Rotation (2 clés + Secret K8s à 2 clés + endpoints + batch) | `KeyRotationTest` vert, lecture v1/v2 OK, idempotence vérifiée, YAML K8s à jour |
| **Étape 5** | §7 Audit + §8 Observabilité | `AuditTest` + `HealthTest` verts, métriques exposées |
| **Étape 6** | §9 Durcissement + §10 Profils + §11 Docs | `ProdHardeningTest` vert, `LIMITES.md` + `SECURITY.md` écrits, `LICENSES.md` à jour |
| **Étape 7** | Relecture : `grep TODO`, `mvn dependency:list`, README relu, Swagger testé à la main | Checklist §14 cochée |

- **Un commit par étape**, message en anglais : `feat(auth): ...`, `feat(rotation): ...`, `fix(errors): ...`, `docs: ...`, `test: ...`.
- Après chaque étape : `./mvnw -q test` vert. Si rouge, ne pas passer à l'étape suivante.

---

## 14. Checklist finale d'acceptation (à cocher ligne par ligne dans la réponse finale)

- [ ] `./mvnw -q test` vert (tous les tests, y compris nouveaux)
- [ ] `./mvnw quarkus:dev` démarre, Swagger UI `/q/swagger-ui` liste toutes les routes, y compris rotation, audit, delete entry
- [ ] Parcours Swagger manuel : create → read → upsert `toto` → delete entry `toto` → rotation → audit → delete set
- [ ] Auth : sans token → 401, owner A sur owner B → 403, admin → audit/rotation globale
- [ ] Rotation : v1 → v2, idempotente, échec partiel géré, lecture v1 sans `previous` → 409
- [ ] Secret K8s : **1 Secret, 2 clés** pendant rotation, `defaultMode: 0400`, `readOnly: true`, `runAsNonRoot`, `secret.yaml.example` présent, aucune vraie clé commitée
- [ ] Erreurs : format `ApiError` partout, pas de stacktrace, `requestId` présent
- [ ] Audit : chaque action §7.2 journalisée, lecture admin + owner, pas de secret dans `audit_log`
- [ ] Validation : chaque règle §5.3 testée, messages sans secret
- [ ] Pagination : format §5.2, `size=101` → 400, `sort` invalide → 400
- [ ] Durcissement : prod sans volume → échec, Swagger UI 404 en prod, headers sécurité, sentinel absent des logs
- [ ] `grep -r "TODO\|FIXME" src/` vide
- [ ] `LICENSES.md` à jour avec chaque nouvelle dépendance
- [ ] `LIMITES.md` + `SECURITY.md` présents et honnêtes
- [ ] `README.md` à jour (quickstart, Swagger, profils, breaking changes, rotation, auth, runbook §4.8)
- [ ] Migrations V3 (+V4 si besoin) présentes pour les 4 DB, idempotentes
- [ ] `k8s/` à jour (1 Secret à 2 clés, probes, resources, non-root)
- [ ] Aucun secret / token / clé réelle commité (vérifier `git status` + `git diff` avant livraison)

---

## 15. Hors périmètre (ne pas faire, même si tentant)

- Rate limiting maison, WAF maison, IDS maison → gateway / reverse proxy, dans `LIMITES.md`.
- OIDC / Keycloak (sauf si choix §3.1 + `docker-compose`).
- Envelope encryption (DEK par set) → évolution future dans `LIMITES.md`, ne pas implémenter maintenant (casserait la rotation §4).
- Rotation asynchrone / file de jobs → hors périmètre, rotation synchrone par batch (§4.7).
- Chiffrement au niveau colonne DB / TDE → hors périmètre, le chiffrement applicatif est le périmètre.
- Multi-région, HSM, backup automatisé → hors périmètre, dans `LIMITES.md`.
- Frontend / UI custom → Swagger UI est l'UI. Pas de page HTML maison.
- Changement de stack (Spring, Node, autre lib crypto) → interdit.
- **Deux Secrets K8s séparés pour les deux clés** → interdit. Un seul Secret, deux entrées (§4.1, §4.3). Justification : atomicité.

---

## 16. Format de la réponse finale de l'agent (imposé)

1. **Ce qui a été fait** — par étape (§13), fichiers créés / modifiés.
2. **Ce qui n'a pas été fait** — avec raison (ex : « rotation asynchrone : hors périmètre §15 »).
3. **Checklist §14** — cochée ligne par ligne, avec mention explicite des lignes non cochées et pourquoi.
4. **Commandes de vérification** — copiables : `./mvnw -q test`, `./mvnw quarkus:dev`, URLs Swagger, `curl` d'exemple pour auth + rotation + audit + Secret K8s à 2 clés.
5. **Limites résiduelles** — renvoyer vers `LIMITES.md`, ne pas les cacher.

**Interdit :** « c'est terminé, tout est parfait », « prod-ready à 100 % », toute affirmation sans test qui la prouve. Si un test est rouge, le dire.
