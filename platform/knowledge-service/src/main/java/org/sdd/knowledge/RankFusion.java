package org.sdd.knowledge;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Объединение независимых поисковых рангов по RRF, без сравнения несопоставимых численных оценок. */
public final class RankFusion {
    /** Константа сглаживания рангов; настраивается только после сравнительных испытаний. */
    private static final double K = 60.0;

    /** Идентификатор фрагмента включает редакцию. */
    public record HitKey(String documentId, String revision, int chunkIndex) {}
    /** Итоговая относительная оценка, не вероятность правильности. */
    public record Ranked(HitKey key, double score) {}

    /** Не создаёт экземпляров. */
    private RankFusion() {}

    /** Суммирует обратные ранги, устраняет дубли одного списка и разрешает равенство устойчивым ключом. */
    public static List<Ranked> fuse(List<List<HitKey>> lists, int limit) {
        Map<HitKey, Double> scores = new HashMap<>();
        for (List<HitKey> list : lists) {
            Set<HitKey> seen = new HashSet<>();
            int rank = 0;
            for (HitKey key : list) {
                if (!seen.add(key)) continue;
                scores.merge(key, 1.0 / (K + ++rank), Double::sum);
            }
        }
        List<Ranked> ranked = new ArrayList<>();
        scores.forEach((key, score) -> ranked.add(new Ranked(key, score)));
        return ranked.stream().sorted(Comparator.comparingDouble(Ranked::score).reversed()
                .thenComparing(item -> item.key().documentId()).thenComparing(item -> item.key().revision())
                .thenComparingInt(item -> item.key().chunkIndex())).limit(limit).toList();
    }
}
