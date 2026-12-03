package io.execvori.storage;

import static org.junit.jupiter.api.Assertions.*;
import io.execvori.control.store.IdempotencyRequest;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.DriverManager;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class HarnessMemoryMigrationTest {
    @TempDir Path directory;

    @Test
    void exactSchemaTenUpgradePreservesFollowUpAndIdempotencyWithVerifiedPrivateBackup() throws Exception {
        Path database=directory.resolve("schema-ten.db");
        UUID project=UUID.randomUUID(),sourceSession=UUID.randomUUID(),targetSession=UUID.randomUUID(),source=UUID.randomUUID(),child=UUID.randomUUID();
        Instant now=Instant.parse("2026-12-03T00:00:00Z");
        String oldHash="a".repeat(64);
        var oldKey=IdempotencyRequest.of("follow-up",source,"prior-follow-up","native-api","Old task",oldHash);
        List<String> names=List.of("V001__execution_store.sql","V002__workspace_execution.sql","V003__managed_worktrees.sql",
                "V004__native_checkpoints.sql","V005__workflows.sql","V006__remote_workers.sql","V007__remote_access.sql",
                "V008__engineering.sql","V009__team_governance.sql","V010__workbench_followups.sql");
        try(var db=DriverManager.getConnection("jdbc:sqlite:"+database.toUri());var statement=db.createStatement()) {
            statement.execute("CREATE TABLE schema_migrations(version INTEGER PRIMARY KEY,name TEXT NOT NULL,checksum TEXT NOT NULL,applied_at TEXT NOT NULL)");
            int version=0;
            for(String name:names) {
                byte[] bytes;try(var resource=SchemaMigrator.class.getResourceAsStream("/db/migration/"+name)){bytes=resource.readAllBytes();}
                for(String sql:new String(bytes,StandardCharsets.UTF_8).split(";")) if(!sql.isBlank())statement.execute(sql);
                insert(db,"INSERT INTO schema_migrations VALUES(?,?,?,?)",++version,name,
                        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)),now);
            }
            statement.execute("PRAGMA user_version=10");
            insert(db,"INSERT INTO projects VALUES(?,?,?,?)",project,"Preserved project",directory,now);
            insert(db,"INSERT INTO sessions VALUES(?,?,?,?)",sourceSession,project,"native-api",now);
            insert(db,"INSERT INTO sessions VALUES(?,?,?,?)",targetSession,project,"native-api",now);
            insert(db,"INSERT INTO runs(id,session_id,prompt,scenario,state,created_at,updated_at) VALUES(?,?,?,'normal','SUCCEEDED',?,?)",
                    source,sourceSession,"Earlier completed task",now,now);
            insert(db,"INSERT INTO runs(id,session_id,prompt,scenario,state,previous_run_id,created_at,updated_at) VALUES(?,?,?,'normal','SUCCEEDED',?,?,?)",
                    child,targetSession,"Old composed transcript",source,now,now);
            insert(db,"INSERT INTO run_followups VALUES(?,?,?,?,?)",child,source,oldHash,"Old task",now);
            insert(db,"INSERT INTO run_idempotency VALUES('follow-up',?,?,?,?,?)",source,oldKey.key(),oldKey.fingerprint(),child,now);
        }
        try(var store=new SqliteExecutionStore(database)) {
            assertEquals(12, store.schemaVersion());
            assertEquals(child,store.findIdempotentRun(oldKey).orElseThrow().run().id());
            assertEquals(source,store.findFollowUp(child).orElseThrow().sourceRunId());
            assertEquals("Old task",store.findFollowUp(child).orElseThrow().userPrompt());
            assertEquals("Old composed transcript",store.findRun(child).orElseThrow().prompt());
            var snapshot=store.upgradeBackup().orElseThrow(); assertEquals(10,snapshot.schemaVersion());
            var inspected=StorageMaintenance.inspect(Path.of(snapshot.file()));
            assertEquals(10,inspected.schemaVersion()); assertTrue(inspected.recoveryQuarantined());
            assertEquals(0,store.projectMemories(project,100,0).revision());
            assertTrue(store.findHarnessContext(child).isEmpty());
            store.createProjectMemory(project,0,"New note","Migrated project remains usable",now);
        }
        try(var reopened=new SqliteExecutionStore(database)) {
            assertTrue(reopened.upgradeBackup().isEmpty());
            assertEquals(child,reopened.findIdempotentRun(oldKey).orElseThrow().run().id());
            assertEquals(1,reopened.projectMemories(project,100,0).revision());
        }
    }
    private static void insert(java.sql.Connection db,String sql,Object... values) throws Exception {
        try(var query=db.prepareStatement(sql)) {
            for(int i=0;i<values.length;i++) {
                Object v=values[i];if(v instanceof UUID || v instanceof Instant || v instanceof Path)v=v.toString();query.setObject(i+1,v);
            }
            query.executeUpdate();
        }
    }
}
