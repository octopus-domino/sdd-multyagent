package org.sdd.orchestrator.bpmn;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RunClockTest {
    @Test void excludeHumanWaitOnceAndKeepConcurrentAutomaticTime(){
        var spans=List.of(new RunClock.Span(10,50,true),new RunClock.Span(30,80,true),
            new RunClock.Span(35,45,false),new RunClock.Span(35,40,false),new RunClock.Span(80,90,false));
        assertEquals(new RunClock.Summary(100,60,40,2),RunClock.compute(0,100,spans.reversed()));
    }
    @Test void rejectClockSkewAndMissingData(){
        assertNull(RunClock.compute(0,10,List.of()));
        assertNull(RunClock.compute(0,10,List.of(new RunClock.Span(1,11,true))));
        assertNull(RunClock.compute(0,10,List.of(new RunClock.Span(4,2,false))));
    }
}
