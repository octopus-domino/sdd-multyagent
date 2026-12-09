package org.sdd.knowledge;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Проверяет сохранение разделов и границы фрагментов. */
class ChunkerTest {
    /** Разделы остаются отдельными фрагментами с заголовками. */
    @Test void markdownSections() {
        var chunks = Chunker.split("# Первый\nописание\n# Второй\nправило");
        assertEquals(2, chunks.size());
        assertTrue(chunks.get(0).contains("описание"));
        assertTrue(chunks.get(1).startsWith("# Второй"));
    }

    /** Длинная строка не превышает лимит и не разрывает суррогатную пару. */
    @Test void boundedUnicode() {
        var chunks = Chunker.split("# Тема\n" + "😀".repeat(3000));
        assertTrue(chunks.size() > 1);
        assertTrue(chunks.stream().allMatch(s -> s.length() <= Chunker.CHUNK_LIMIT && s.startsWith("# Тема")));
        assertEquals(3000, chunks.stream().mapToLong(s -> s.codePoints().filter(c -> c == 0x1f600).count()).sum());
    }
}
