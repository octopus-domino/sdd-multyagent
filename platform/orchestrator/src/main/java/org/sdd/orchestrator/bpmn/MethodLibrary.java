package org.sdd.orchestrator.bpmn;

import java.util.*;

/** Versioned local recipes. Four source adaptations retain the upstream BMAD revision.
 * A method guides the author only where a model is needed. It cannot grant permissions. */
final class MethodLibrary {
    private MethodLibrary(){}
    record Recipe(String stage,String owner,String instruction){}
    static final Map<String,Recipe> recipes=Map.ofEntries(
        Map.entry("DISCOVER",new Recipe("requirements","analyst","Выдели акторов, границы задачи и наблюдаемый результат. Для каждого правила сопоставь пример успеха и отказа. Отметь нерешённые вопросы.")),
        Map.entry("SLICE",new Recipe("implementation-plan","lead","Выдели самостоятельно проверяемый результат пользователя. Сопоставь цель, реализацию и приёмку. Общие зависимости зафиксируй один раз.")),
        Map.entry("CONTEXT",new Recipe("architecture","architect","Зафиксируй только влияющие на решение ограничения проекта, границы ответственности и проверяемые исключения. Ссылайся на принятые правила.")),
        Map.entry("BOUNDARIES",new Recipe("architecture-model","architect","Сопоставь решения с компонентами и направлением связей. Проверь владельца данных и пересечение границ доверия.")),
        Map.entry("CONTRACT",new Recipe("api","architect","Сопоставь операции модели и требования с operationId. Проверь схемы входа, ошибки, примеры и обратную совместимость.")),
        Map.entry("EXAMPLES",new Recipe("test-plan","qa","Построй классы эквивалентности по правилам. Для границ, отказов и восстановления укажи наблюдаемое ожидание и связь с требованием.")),
        Map.entry("CASES",new Recipe("contract-tests","sdet","Сопоставь сценарии операциям и кодам ответа. Выдели непокрытые условия и не дублируй уже покрытые комбинации.")),
        Map.entry("BUILD",new Recipe("code","developer","Для изменённого поведения проверь положительный и отрицательный примеры. Используй UNIT/1 в пределах контракта этапа. До получения квитанции выполнение не подтверждено.")),
        Map.entry("COVER",new Recipe("automated-tests","sdet","Сверь сценарии с модульными тестами разработчика. Добавь только недостающие исполняемые проверки, свяжи каждую с исходным сценарием.")),
        Map.entry("VERIFY",new Recipe("quality-review","qa","Сопоставь критерии с квитанциями именно этой сборки. Раздели дефекты, непроверенные условия и сбои инфраструктуры.")),
        Map.entry("TRIAGE",new Recipe("developer-review","developer","Проверь воспроизводимость на проверяемом коммите. Сгруппируй одинаковые исправления, сохрани исходные ID. Различай дефект, вопрос и улучшение.")),
        Map.entry("DRIFT",new Recipe("architecture-review","architect","Сверь реализованные зависимости с архитектурной моделью. Обоснуй каждое отклонение ссылкой на решение и файл.")),
        Map.entry("HEAD",new Recipe("pr-review","lead","Сверь коммит PR с проверенным коммитом. Проверь нерешённые замечания и изменения после последнего прогона.")),
        Map.entry("DEPLOY",new Recipe("deployment","devops","Проследи путь от сборки до среды. Определи предусловия, проверку готовности, обратимость миграций и откат.")),
        Map.entry("OPERATE",new Recipe("runbook","operations","Свяжи симптомы с сигналами, безопасной диагностикой и условиями эскалации. Укажи способ проверки восстановления.")),
        Map.entry("RELEASE",new Recipe("release-review","lead","Сопоставь версию поставки с квитанциями, согласованиями и планом отката. Выдели блокирующие условия, не выдавай отсутствие данных за успех.")));
    static Map<String,String> stages(){
        var result=new TreeMap<String,String>();
        recipes.forEach((key,recipe)->result.put(key,recipe.stage()));
        return Map.copyOf(result);
    }
    static String instruction(String key){
        return "NONE".equals(key)?"":recipes.get(key).instruction();
    }
}
