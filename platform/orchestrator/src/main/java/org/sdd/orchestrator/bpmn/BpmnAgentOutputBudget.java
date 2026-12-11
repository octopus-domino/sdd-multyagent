package org.sdd.orchestrator.bpmn;

/** Output formatting within the existing admitted adapter limit. Never truncate an artifact. */
public final class BpmnAgentOutputBudget {
    private BpmnAgentOutputBudget(){}
    public static String instruction(String type){
        String common="Транспортный предел: 16000 символов всего ответа, включая JSON-синтаксис. "+
            "Цель — не более 12000 символов. Верни одну строку JSON без форматирующих пробелов, переносов и Markdown-ограждений. "+
            "Сократи повторы и вводные фразы, используй короткие title и statement. "+
            "Сохрани все обязательные поля, смысл, трассировку, согласованные ID и защищённые человеческие пункты. "+
            "Не обрезай JSON, исходники или утверждённые требования. Не добавляй пояснения вне JSON.";
        if("requirements".equals(type))return common+
            " Для нового ТЗ ориентир 6000–10000 символов: объединяй близкие требования, сохраняя все операции, ограничения и ошибки. "+
            "Один критерий может проверять несколько конкретных примеров одного требования. "+
            "Краткий summary с открытыми вопросами; каждый REQUIREMENT имеет CRITERION. "+
            "Не повторяй одно правило в нескольких узлах; files={}, apiChange=NONE. "+
            "Для доработки сохранение принятых ID и защищённых значений имеет приоритет над сокращением.";
        return common;
    }
}
