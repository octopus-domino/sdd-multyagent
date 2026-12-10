package org.sdd.pilot;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;

/** Exercises the actual offline Maven/JUnit lifecycle. */
class ProbeTest {
    /** Verifies the synthetic fixture. */
    @Test void value() { assertEquals(7, Probe.value()); }
}
