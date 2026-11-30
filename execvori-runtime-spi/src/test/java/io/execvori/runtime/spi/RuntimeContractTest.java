package io.execvori.runtime.spi;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import java.time.Instant;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class RuntimeContractTest {
    @Test
    void capabilitiesAreAnImmutableSnapshotAndMissingCapabilityIsExplicit() {
        var source = new HashSet<>(Set.of(RuntimeCapability.STREAMING_TEXT));
        var descriptor = new RuntimeDescriptor("stub", "Demo", "1", source);
        source.add(RuntimeCapability.RESUME);
        var error = assertThrows(UnsupportedCapabilityException.class,
                () -> descriptor.requireCapability(RuntimeCapability.RESUME));
        assertEquals("stub", error.runtimeId());
        assertEquals(RuntimeCapability.RESUME, error.capability());
        assertThrows(UnsupportedOperationException.class, () -> descriptor.capabilities().clear());
    }

    @Test
    void eventTypeCannotDisagreeWithPayloadAndSequenceMustBePositive() {
        var payload = new EventPayload.TextDelta("demo");
        assertThrows(IllegalArgumentException.class, () -> new RuntimeEvent(UUID.randomUUID(), UUID.randomUUID(),
                1, Instant.now(), "stub", 1, EventType.RUN_FINISHED, payload));
        assertThrows(IllegalArgumentException.class, () -> new RuntimeEvent(UUID.randomUUID(), UUID.randomUUID(),
                0, Instant.now(), "stub", 1, EventType.TEXT_DELTA, payload));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "\t\n"})
    void blankInstructionsAreRejectedAtTheRuntimeBoundary(String prompt) {
        assertThrows(IllegalArgumentException.class, () -> new RunRequest(UUID.randomUUID(), prompt));
    }
}
