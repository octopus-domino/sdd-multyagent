import java.util.List;
import org.sdd.common.LocalEndpoint;
import org.sdd.knowledge.Chunker;
import org.sdd.knowledge.RankFusion;

/** Независимые от Maven проверки трёх классов, исполняемые только средствами JDK 21. */
public final class CoreChecks {
    /** Количество фактически пройденных проверок. */
    private static int checks;
    /** Вспомогательный класс не имеет экземпляров. */
    private CoreChecks() {}

    /** Учитывает проверку только при успешном условии. */
    private static void check(boolean ok) {
        if (!ok) throw new AssertionError("check " + checks);
        checks++;
    }

    /** Проверяет обязательный отказ. */
    private static void reject(Runnable action) {
        try {
            action.run();
            throw new AssertionError("expected rejection");
        } catch (IllegalArgumentException ex) {
            checks++;
        }
    }

    /** Проверяет ограничения адресов, обработку Unicode и объединение поисковых рангов. */
    public static void main(String[] args) {
        for (String url: List.of("http://127.0.0.1:8080", "https://10.1.2.3:443", "http://172.16.0.1:123/", "http://192.168.1.1:8080")) check(LocalEndpoint.validate(url)!=null);
        for (String url: List.of("http://8.8.8.8:80", "http://localhost:80", "http://169.254.169.254:80", "http://10.1.2.3:80/x", "http://10.1.2.3:80?q=x", "http://u@10.1.2.3:80", "http://0177.0.0.1:80", "http://172.32.0.1:80", "file:///etc/passwd", "http://127.0.0.1:65536", "http://127.0.0.1:80#x")) reject(()->LocalEndpoint.validate(url));
        var chunks=Chunker.split("# Первый\nописание\n# Второй\nправило");
        check(chunks.size()==2); check(chunks.get(0).contains("описание")); check(chunks.get(1).startsWith("# Второй"));
        chunks=Chunker.split("# Тема\n"+"😀".repeat(3000));
        check(chunks.size()>1); check(chunks.stream().allMatch(s->s.length()<=Chunker.CHUNK_LIMIT && s.startsWith("# Тема")));
        check(chunks.stream().mapToLong(s->s.codePoints().filter(c->c==0x1f600).count()).sum()==3000);
        reject(()->Chunker.split("# Topic\n".repeat(65)));
        check(Chunker.split(" \n").isEmpty());
        var a=new RankFusion.HitKey("a","1",0); var b=new RankFusion.HitKey("b","1",0); var c=new RankFusion.HitKey("c","1",0);
        var ranks=RankFusion.fuse(List.of(List.of(a,a,b), List.of(c,b)),3);
        check(ranks.getFirst().key().equals(b)); check(ranks.size()==3); check(Math.abs(ranks.stream().filter(r->r.key().equals(a)).findFirst().orElseThrow().score()-1.0/61)<1e-10);
        check(RankFusion.fuse(List.of(List.of()),10).isEmpty()); check(RankFusion.fuse(List.of(List.of(a,b)),1).size()==1);
        System.out.println("PASS: "+checks+" assertions");
    }
}
