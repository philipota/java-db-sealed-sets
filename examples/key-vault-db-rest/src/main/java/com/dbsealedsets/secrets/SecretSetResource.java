package com.dbsealedsets.secrets;
import jakarta.inject.Inject;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.BadRequestException;
import io.quarkus.panache.common.Sort;
import java.util.*;
import org.eclipse.microprofile.openapi.annotations.Operation;
import org.eclipse.microprofile.openapi.annotations.parameters.Parameter;
import org.eclipse.microprofile.openapi.annotations.parameters.RequestBody;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponses;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.ExampleObject;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.tags.Tag;
import org.eclipse.microprofile.openapi.annotations.security.SecurityRequirement;
import org.eclipse.microprofile.openapi.annotations.security.SecurityScheme;
import org.eclipse.microprofile.openapi.annotations.enums.SecuritySchemeType;
/** REST CRUD for encrypted sets. Swagger UI: http://localhost:8080/q/swagger-ui */
@Path("/")
@Produces(MediaType.APPLICATION_JSON) @Consumes(MediaType.APPLICATION_JSON)
@Tag(name = "Secret Sets", description = "CRUD for encrypted secret sets. One owner -> MANY sets. Identity = set id. Values stored encrypted (Tink AES-256-GCM) and decrypted on read.")
@SecurityScheme(securitySchemeName = "bearerAuth", type = SecuritySchemeType.HTTP, scheme = "bearer", bearerFormat = "JWT")
@SecurityRequirement(name = "bearerAuth")
public class SecretSetResource {
    private static final java.util.regex.Pattern KEY_PATTERN = java.util.regex.Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._-]{0,127}$");

    @Inject SecretSetService svc;
    @Inject AuditService audit;
    @Schema(description = "Body to create / replace a whole secret set.")
    public record SetRequest(@Schema(description = "Secrets in cleartext - encrypted by the server before INSERT.", example = "{\"user\": \"svc_a\", \"password\": \"passA\"}") Map<String,String> secrets){}
    @Schema(description = "Body to set one entry.")
    public record EntryRequest(@Schema(description = "New value for this entry.", example = "newPassword") String value){}
    @Schema(description = "A secret set, without its secrets.")
    public record SetSummary(@Schema(description = "Set id - use it for all GET / PUT / DELETE on this set.", example = "11111111-2222-3333-4444-555555555555") UUID id, @Schema(description = "Label only. NOT unique.", example = "db-prod") String name, @Schema(description = "Master key version.", example = "1") int keyVersion){}
    public record PagedSets(java.util.List<SetSummary> items, int page, int size, long total, int totalPages, boolean hasNext, boolean hasPrevious) {}
    @POST @Path("/api/owners/{ownerId}/secret-sets")
    @Operation(summary = "CREATE - Insert a new encrypted secret set", description = "Always INSERTs a new row, even if a set with the same name already exists. Returns the new set id.")
    @APIResponses({ @APIResponse(responseCode = "200", description = "Set created"), @APIResponse(responseCode = "500", description = "Encryption or DB error") })
    public SetSummary create(@Parameter(description = "Owner id (UUID).", example = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee", required = true) @PathParam("ownerId") UUID owner, @Parameter(description = "Label for the new set. NOT unique.", example = "db-prod") @QueryParam("name") @DefaultValue("default") String name, @RequestBody(description = "Secrets to encrypt and store.", required = true, content = @Content(examples = @ExampleObject(value = "{\"secrets\": {\"user\": \"svc_a\", \"password\": \"passA\"}}"))) SetRequest req) throws Exception {
        var r = svc.createSet(owner, name, req.secrets()); return new SetSummary(r.id(), r.name(), r.keyVersion());
    }
    @POST @Path("/api/owners/{ownerId}/secret-sets/bulk")
    @Operation(summary = "CREATE bulk - Insert several encrypted sets at once", description = "Body = { \"db-prod\": {\"password\": \"p1\"}, \"stripe\": {\"api-key\": \"k1\"} }.")
    @APIResponse(responseCode = "200", description = "Sets created")
    public List<SetSummary> createBulk(@Parameter(description = "Owner id (UUID).", required = true) @PathParam("ownerId") UUID owner, @RequestBody(description = "Map name -> secrets.", required = true, content = @Content(examples = @ExampleObject(value = "{\"db-prod\": {\"password\": \"p1\"}, \"stripe\": {\"api-key\": \"k1\"}}"))) Map<String,Map<String,String>> body) throws Exception {
        return svc.createSets(owner, body).stream().map(r -> new SetSummary(r.id(), r.name(), r.keyVersion())).toList();
    }
    @GET @Path("/api/owners/{ownerId}/secret-sets")
    @Operation(summary = "READ - List all sets of an owner (no secrets)", description = "Returns id + name + keyVersion only.")
    @APIResponse(responseCode = "200", description = "List of sets")
    public PagedSets list(@PathParam("ownerId") UUID owner,
        @QueryParam("page") @DefaultValue("0") int page,
        @QueryParam("size") @DefaultValue("20") int size,
        @QueryParam("name") String name,
        @QueryParam("sort") @DefaultValue("createdAt,desc") String sort) {
    if (page < 0) throw new BadRequestException("page must be >= 0");
    if (size < 1 || size > 100) throw new BadRequestException("size must be between 1 and 100");
    Sort s = parseSort(sort);
    java.util.List<com.dbsealedsets.keyvaultdb.SecretSetInfo> items = svc.listSetSummaries(owner, name, page, size, s);
    long total = svc.countSets(owner, name);
    int totalPages = size == 0 ? 0 : (int) Math.ceil((double) total / size);
    boolean hasNext = page + 1 < totalPages;
    boolean hasPrevious = page > 0;
    return new PagedSets(items.stream().map(r -> new SetSummary(r.id(), r.name(), r.keyVersion())).toList(), page, size, total, totalPages, hasNext, hasPrevious);
}
    private Sort parseSort(String sort) {
        if (sort == null || sort.isBlank()) sort = "createdAt,desc";
        String[] parts = sort.split(",");
        if (parts.length != 2) throw new BadRequestException("sort must be field,dir");
        String field = parts[0].trim();
        String dir = parts[1].trim().toLowerCase();
        if (!java.util.Set.of("name","createdAt","updatedAt").contains(field)) throw new BadRequestException("invalid sort field");
        if (!dir.equals("asc") && !dir.equals("desc")) throw new BadRequestException("invalid sort direction");
        Sort s = Sort.by(field);
        return dir.equals("desc") ? s.descending() : s.ascending();
    }
    @GET @Path("/api/owners/{ownerId}/secret-sets/count")
    @Operation(summary = "READ - Count sets of an owner", description = "Returns {\"count\": N}.")
    @APIResponse(responseCode = "200", description = "Count")
    public Map<String,Long> count(@Parameter(description = "Owner id (UUID).", required = true) @PathParam("ownerId") UUID owner){ Map<String,Long> o = new HashMap<>(); o.put("count", svc.countSets(owner)); return o; }
    @GET @Path("/api/owners/{ownerId}/secret-sets/{id}")
    @Operation(summary = "READ - Read one set decrypted, by id", description = "Decrypts the set with Tink (AES-256-GCM, AAD over owner, set, name and key version) and returns its secrets in cleartext.")
    @APIResponses({ @APIResponse(responseCode = "200", description = "Decrypted set"), @APIResponse(responseCode = "404", description = "Set not found for this owner") })
    public Map<String,String> getById(@Parameter(description = "Owner id (UUID).", required = true) @PathParam("ownerId") UUID owner, @Parameter(description = "Set id, returned by POST create.", required = true) @PathParam("id") UUID id) throws Exception { return svc.readSetById(owner, id); }
    @GET @Path("/api/owners/{ownerId}/secret-sets/{id}/entries/{key}")
    @Operation(summary = "READ - Read one entry of a set, by id + key", description = "Decrypts the set, returns { key: value } for one entry.")
    @APIResponse(responseCode = "200", description = "One entry")
    public Map<String,String> getEntry(@Parameter(description = "Owner id (UUID).", required = true) @PathParam("ownerId") UUID owner, @Parameter(description = "Set id.", required = true) @PathParam("id") UUID id, @Parameter(description = "Entry key.", example = "password", required = true) @PathParam("key") String key) throws Exception { validateKey(key); Map<String,String> o = new HashMap<>(); o.put(key, svc.readEntry(owner, id, key).orElseThrow(() -> new NotFoundException(key))); return o; }
    @PUT @Path("/api/owners/{ownerId}/secret-sets/{id}")
    @Operation(summary = "UPDATE - Replace a whole set, by id", description = "Re-encrypts the whole set with the new secrets. Same id.")
    @APIResponse(responseCode = "200", description = "Set replaced")
    public Map<String,String> putById(@Parameter(description = "Owner id (UUID).", required = true) @PathParam("ownerId") UUID owner, @Parameter(description = "Set id.", required = true) @PathParam("id") UUID id, @RequestBody(description = "New secrets for the whole set.", required = true, content = @Content(examples = @ExampleObject(value = "{\"secrets\": {\"user\": \"svc_a\", \"password\": \"new\"}}"))) SetRequest req) throws Exception { svc.updateSet(owner, id, req.secrets()); Map<String,String> o = new HashMap<>(); o.put("status", "saved"); return o; }
    @PUT @Path("/api/owners/{ownerId}/secret-sets/{id}/entries/{key}")
    @Operation(summary = "UPDATE - Set one entry of a set, by id + key (upsert)", description = "Decrypts, upserts one entry (adds it if missing, overwrites if present), re-encrypts. Example: PUT /{id}/entries/toto {\"value\": \"v\"}")
    @APIResponse(responseCode = "200", description = "Entry updated")
    public Map<String,String> putEntry(@Parameter(description = "Owner id (UUID).", required = true) @PathParam("ownerId") UUID owner, @Parameter(description = "Set id.", required = true) @PathParam("id") UUID id, @Parameter(description = "Entry key.", example = "toto", required = true) @PathParam("key") String key, @RequestBody(description = "New value.", required = true, content = @Content(examples = @ExampleObject(value = "{\"value\": \"new\"}"))) EntryRequest req) throws Exception { svc.updateEntry(owner, id, key, req.value()); Map<String,String> o = new HashMap<>(); o.put("status", "saved"); return o; }
    @DELETE @Path("/api/owners/{ownerId}/secret-sets/{id}/entries/{key}")
    @Operation(summary = "DELETE - Delete one entry of a set, by id + key")
    public Map<String,String> deleteEntry(@PathParam("ownerId") UUID owner, @PathParam("id") UUID id, @PathParam("key") String key) throws Exception {
        validateKey(key);
        boolean existed = svc.deleteEntry(owner, id, key);
        Map<String,String> o = new HashMap<>();
        o.put("status", "deleted");
        o.put("existed", String.valueOf(existed));
        return o;
    }
    @DELETE @Path("/api/owners/{ownerId}/secret-sets/{id}")
    @Operation(summary = "DELETE - Delete one set, by id", description = "Deletes the row. Only this set - other sets with the same name are untouched.")
    @APIResponse(responseCode = "200", description = "Set deleted")
    public Map<String,String> delete(@Parameter(description = "Owner id (UUID).", required = true) @PathParam("ownerId") UUID owner, @Parameter(description = "Set id.", required = true) @PathParam("id") UUID id){ svc.deleteSet(owner, id); Map<String,String> o = new HashMap<>(); o.put("status", "deleted"); return o; }
    @DELETE @Path("/api/owners/{ownerId}/secret-sets")
    @Operation(summary = "DELETE - Delete ALL sets of an owner", description = "Danger: deletes every set of this owner. Requires the exact query parameter confirm=DELETE_ALL.")
    @APIResponse(responseCode = "200", description = "All sets deleted")
    @APIResponse(responseCode = "400", description = "Missing or invalid confirm parameter")
    public Map<String,String> deleteAll(@Parameter(description = "Owner id (UUID).", required = true) @PathParam("ownerId") UUID owner,
            @Parameter(description = "Must be exactly DELETE_ALL.", example = "DELETE_ALL", required = true) @QueryParam("confirm") String confirm){
        if (!"DELETE_ALL".equals(confirm)) {
            try { audit.record("DELETE_ALL_SETS_REJECTED", owner, owner, null, null, false, "invalid_confirm"); } catch (Exception ignore) {}
            throw new BadRequestException("confirm must be exactly DELETE_ALL");
        }
        svc.deleteAllSets(owner); Map<String,String> o = new HashMap<>(); o.put("status", "all_deleted"); return o;
    }

    private static void validateKey(String key) {
        if (key == null || !KEY_PATTERN.matcher(key).matches()) throw new BadRequestException("invalid secret key");
    }
}
