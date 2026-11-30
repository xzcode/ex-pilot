package io.execvori.control;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import io.execvori.domain.RunState;
import org.junit.jupiter.api.Test;

class DemoServiceTest {
    @Test
    void facadeReturnsIndependentImmutableDemoResultsWithoutEchoingInput() {
        DemoService service = new DemoService();
        String privateInput = "EXAMPLE_INPUT_NOT_TO_BE_ECHOED";
        DemoResult first = service.run(privateInput);
        DemoResult second = service.run("another demo");
        assertEquals("stub", first.runtimeId());
        assertEquals(RunState.SUCCEEDED, first.run().state());
        assertNotEquals(first.run().id(), second.run().id());
        assertNotEquals(first.run().sessionId(), second.run().sessionId());
        assertFalse(first.toString().contains(privateInput));
        assertThrows(UnsupportedOperationException.class, () -> first.events().clear());
        assertThrows(UnsupportedOperationException.class, () -> service.runtimes().clear());
    }

    @Test
    void blankPromptAndCrossRunEventMixingAreRejected() {
        DemoService service = new DemoService();
        assertThrows(IllegalArgumentException.class, () -> service.run("  "));
        DemoResult first = service.run("first");
        DemoResult second = service.run("second");
        assertThrows(IllegalArgumentException.class, () -> new DemoResult("stub", first.run(), second.events()));
    }
}
