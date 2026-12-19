package com.exzone.pilot.mobile

import java.nio.file.Files
import java.nio.file.StandardCopyOption
import org.junit.Assert.*
import org.junit.Test

class SessionOwnershipTest {
    private val first = ConnectionAddress.parse("https://first.example")!!
    private val second = ConnectionAddress.parse("https://second.example")!!

    @Test fun coldStartCanReuseOnlyThePersistedOrigin() {
        val directory = Files.createTempDirectory("ex-pilot-session-owner")
        val file = directory.resolve("origin")
        fun process() = SessionOwnership(
            { if (Files.exists(file)) Files.readString(file).ifEmpty { null } else null },
            { value ->
                val temporary = directory.resolve("next")
                Files.writeString(temporary, value ?: "")
                Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                true
            }
        )
        try {
            assertFalse(process().canReuse(first))
            assertTrue(process().claimEmptyJar(first))
            assertTrue(process().canReuse(first))
            assertFalse(process().canReuse(second))
        } finally { Files.deleteIfExists(file); Files.deleteIfExists(directory.resolve("next")); Files.delete(directory) }
    }

    @Test fun interruptionDuringCookieClearingCannotRestoreTheOldOwnership() {
        var persisted: String? = first.origin
        fun process() = SessionOwnership({ persisted }, { persisted = it; true })
        assertTrue(process().invalidateBeforeClearing())
        // A new process starts before cookie clearing or the target load has completed.
        assertFalse(process().canReuse(first))
        assertFalse(process().canReuse(second))
        assertTrue(process().claimEmptyJar(second))
        assertFalse(process().canReuse(first))
        assertTrue(process().canReuse(second))
    }

    @Test fun failedPersistenceDoesNotAuthorizeAConnectionTransition() {
        val policy = SessionOwnership({ first.origin }, { false })
        assertFalse(policy.invalidateBeforeClearing())
        assertFalse(policy.claimEmptyJar(second))
        assertFalse(policy.canReuse(second))
    }
}
