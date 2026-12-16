package org.sdd.orchestrator.bpmn;

/** Editorial guidance is separate from the transport limits. Never truncate an artifact. */
public final class BpmnAgentOutputBudget {
    private BpmnAgentOutputBudget(){}

    static final String WRITING="""
        Сразу дай результат. Каждая фраза должна менять понимание задачи, решение, действие или способ проверки.
        Убери вводные, повторы и пересказ обсуждения. Вместо «обеспечить корректную работу» укажи наблюдаемое поведение.
        Сохрани условия, числа, единицы, исключения, риски, точные ссылки и неопределённость. Не выдумывай детали.
        В тексте называй объекты по смыслу, ID храни в полях связей. Новые сокращения раскрывай как «Название (ABC)».
        """;

    static String substance(String type){
        String focus=switch(type){
            case "requirements" -> "Отдели потребность от реализации. Для каждого условия укажи проверяемый результат, включая ошибки и границы.";
            case "implementation-plan" -> "Для задачи укажи результат, необходимые входы и признак готовности. Не копируй ТЗ.";
            case "architecture" -> "Укажи решение, определившее его ограничение, существенную альтернативу и последствия выбора.";
            case "architecture-model" -> "Для компонента укажи ответственность, для связи — кто кому что передаёт и зачем. В architecture-model.json каждый элемент services обязан содержать ровно id, name и system. system — точный id из systems. Проверь каждую ссылку. Для связей каждое relationships[].description — 1–500 символов. Не дублируй ADR и тестовые сценарии.";
            case "api" -> "Укажи смысл операции, входы, результат и ошибки. Не пересказывай схему из файла.";
            case "test-plan","contract-tests","automated-tests" -> "Для каждой проверки укажи исходное состояние, действие и наблюдаемый результат. Отличай сценарий от факта прогона.";
            case "code" -> "Опиши изменённое поведение и важные ограничения. Не пересказывай исходники.";
            case "deployment","runbook" -> "Укажи условия запуска, действия, признак успеха и порядок восстановления при сбое.";
            case "quality-review","developer-review","architecture-review","pr-review","release-review" ->
                "Дай вывод, фактическое основание и остаточный риск. Явно отдели непроверенное от подтверждённого.";
            default -> "";
        };
        return "\nВ title назови предмет. В summary дай итог и нерешённые вопросы без повтора пунктов. "+focus+
            " Лимиты — только технический максимум. Полнота важнее краткости. Сохраняй необходимую для проверки детализацию. Если человек решил оставить текст полностью, сохрани его.";
    }

    static boolean oversized(String code){
        return code!=null && (code.equals("codex-answer-too-long")||code.endsWith("-codex-answer-too-long"));
    }

    static String sizeCorrection(int failures){
        if(failures==0)return "";
        return "Предыдущий ответ превысил 16000 символов. Сначала распредели место между всеми обязательными элементами. "+
            "Ориентир на первый JSON с ключами и экранированием — "+(failures==1?11000:9000)+" символов. "+
            "Убери пересказ входов, вводные и повторы. Не удаляй обязательные элементы, условия, связи, защищённый текст и содержимое файлов. "+
            "Верни законченный ответ в запрошенном формате без обрезки.";
    }

    static String planContract(){
        var owners=new java.util.TreeMap<String,java.util.List<String>>();
        for(var type:new java.util.TreeSet<>(BpmnProductOperations.artifactTypes())){
            if(!java.util.Set.of("requirements","implementation-plan").contains(type))
                owners.computeIfAbsent(PlanTasks.owner(type),k->new java.util.ArrayList<>()).add(type);
        }
        return " Число TASK определяй по результатам истории. Один тип результата можно использовать несколько раз или пропустить. "+
            "Обязательные этапы и проверки выполняет BPMN независимо от числа задач. Не требуй карточку на каждый этап. "+
            "Каждой работе дай уникальный id, title, role, artifactType и links на REQUIREMENT. В statement укажи действие, результат, зависимости и проверку. "+
            "Допустимые сочетания role и artifactType (справочник, количество задач свободное) "+owners+".";
    }

    public static String instruction(String type){
        String common="До 16000 символов на весь ответ. Верни одну строку JSON без форматирующих пробелов и Markdown-ограждений. "+
            "Сохрани все обязательные поля, трассировку, согласованные ID и содержание защищённых человеком пунктов. "+
            "Не обрезай JSON, исходники или утверждённые требования. Без пояснений вне JSON.";

        if("implementation-plan".equals(type))return common+planContract();
        if("requirements".equals(type))return common+
            " У каждого REQUIREMENT должен быть CRITERION. Можно объединить примеры одного правила без потери условий. files={}, apiChange=NONE.";
        return common;
    }
}
