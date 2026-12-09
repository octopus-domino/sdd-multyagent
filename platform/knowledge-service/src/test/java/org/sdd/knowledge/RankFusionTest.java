package org.sdd.knowledge;

import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Проверяет объединение рангов и независимость от дублей. */
class RankFusionTest {
    /** Материал, найденный обоими поисками, поднимается выше одиночного результата. */
    @Test void overlapAndDeduplication() {
        var a = new RankFusion.HitKey("a", "1", 0);
        var b = new RankFusion.HitKey("b", "1", 0);
        var c = new RankFusion.HitKey("c", "1", 0);
        var result = RankFusion.fuse(List.of(List.of(a,a,b), List.of(c,b)), 3);
        assertEquals(b, result.getFirst().key());
        assertEquals(3, result.size());
        assertEquals(1.0 / 61, result.stream().filter(r -> r.key().equals(a)).findFirst().orElseThrow().score(), 1e-10);
    }

    /** Пустые списки не образуют выдуманных результатов. */
    @Test void noEvidence() {
        assertTrue(RankFusion.fuse(List.of(List.of()), 10).isEmpty());
    }
}
