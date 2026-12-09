package org.sdd.knowledge;

import java.util.ArrayList;
import java.util.List;

/** Разбиение текстовых документов на ограниченные фрагменты с сохранением контекста заголовков. */
public final class Chunker {
    /** Верхняя граница одного фрагмента в символах UTF-16. */
    public static final int CHUNK_LIMIT = 1800;
    /** Предел фрагментов одного документа; защищает от дорогой индексации. */
    public static final int MAX_CHUNKS = 64;

    /** Не создаёт экземпляров. */
    private Chunker() {}

    /** Разбивает Markdown по разделам и строкам; длинные строки режутся без потери символов.
     * Для остальных форматов применяется тот же ограниченный текстовый режим.
     * Структурный разбор Java/OpenAPI будет отдельным адаптером. */
    public static List<String> split(String content) {
        List<String> result = new ArrayList<>();
        String heading = "";
        StringBuilder buffer = new StringBuilder();
        for (String line : content.split("\\R", -1)) {
            if (line.matches("^#{1,6}\\s+.*") && line.length() <= 200) {
                flush(result, buffer);
                heading = line;
                buffer.append(heading).append('\n');
                continue;
            }
            String remaining = line + "\n";
            while (!remaining.isEmpty()) {
                if (buffer.isEmpty() && !heading.isEmpty()) buffer.append(heading).append('\n');
                int length = Math.min(remaining.length(), CHUNK_LIMIT - buffer.length());
                if (length > 0 && length < remaining.length() && Character.isHighSurrogate(remaining.charAt(length - 1))) length--;
                if (length == 0) {
                    flush(result, buffer);
                    continue;
                }
                buffer.append(remaining, 0, length);
                remaining = remaining.substring(length);
                if (buffer.length() == CHUNK_LIMIT || !remaining.isEmpty()) flush(result, buffer);
            }
        }
        flush(result, buffer);
        return List.copyOf(result);
    }

    /** Не добавляет пустые фрагменты и останавливает чрезмерно раздробленные документы. */
    private static void flush(List<String> result, StringBuilder buffer) {
        if (!buffer.toString().isBlank()) {
            if (result.size() >= MAX_CHUNKS) throw new IllegalArgumentException("Too many chunks");
            result.add(buffer.toString());
        }
        buffer.setLength(0);
    }
}
