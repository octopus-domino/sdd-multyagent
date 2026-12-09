import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

/** Учебная проверка различимости состояний контракта. */
class DemoResultTest {
    /** Проверяет, что неопределённый результат не равен положительному. */
    @Test
    void unknownIsNotValid() {
        assertNotEquals(DemoResult.VALID, DemoResult.INDETERMINATE);
    }
}
