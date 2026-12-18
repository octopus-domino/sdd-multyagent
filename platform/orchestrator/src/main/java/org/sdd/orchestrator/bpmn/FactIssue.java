package org.sdd.orchestrator.bpmn;

import org.sdd.common.ApiError;

/** Only schema keys and fixed diagnostic codes cross the retry boundary. */
final class FactIssue {
    private FactIssue(){}
    private static final String PREFIX="bpmn-assembly-object-format-fact-";
    static boolean matches(String code){
        return "bpmn-assembly-object-facts".equals(code)||code!=null&&code.startsWith(PREFIX);
    }
    static ApiError error(String rule){return AssemblyFormat.error("fact-"+rule);}
    static void require(boolean valid,String rule){if(!valid)throw error(rule);}
    static String hint(String code){
        if(!code.startsWith(PREFIX))return "";
        String key=code.substring(PREFIX.length());
        if(key.startsWith("missing-"))return "Заполни обязательное поле facts."+key.substring(8);
        if(key.startsWith("text-"))return "facts."+key.substring(5)+" · непустая строка до 480 знаков без переносов и пробелов по краям";
        if(key.startsWith("extra-")){
            var names=new java.util.StringJoiner(", ");
            ModelFacts.SCHEMA.path(key.substring(6).toUpperCase(java.util.Locale.ROOT)).fieldNames().forEachRemaining(names::add);
            return "Лишние поля facts. Оставь только "+names;
        }
        if(key.startsWith("value-")){
            String field=key.substring(6);
            return "facts."+field+" · "+switch(field){
                case "method"->"GET, POST, PUT, PATCH или DELETE";
                case "status"->"строковый HTTP-код 200–299";
                case "path"->"путь от / без .., параметры передай отдельно";
                case "access"->"bearer или public";
                case "required","key"->"строка true или false";
                case "type"->"string, integer, number или boolean";
                case "operator"->"EQ, NE, LT, LE, GT или GE";
                case "request","response"->"идентификатор типа до 48 знаков или -";
                case "operation"->"идентификатор до 64 знаков, первая буква латинская";
                default->"латинский идентификатор до 48 знаков, начинается с буквы";
            };
        }
        if(key.startsWith("java-line-"))return "Синтаксис Java в facts.source, строка "+key.substring(10)+". Проверь закрытие скобок и выражения.";
        return switch(key){
            case "task"->"Укажи artifactType работы и соответствующую ему роль исполнителя";
            case "title"->"Нужен непустой title узла до 200 символов";
            case "mixedlinks"->"Передай только итоговый список links без add и drop";
            case "mixedfacts"->"Передай изменённые поля в facts без delta и statement";
            case "refs"->"Проверь links. Используй уникальные ID из разрешённых источников и обязательные связи этапа";
            case "repair"->"Для исправления нужен ID отклонённого объекта. Сохрани остальные объекты и ранее принятые файлы";
            case "kind"->"Укажи допустимый kind текущего этапа";
            case "shape"->"Для нового узла передай объект facts по kind, без statement и set";
            case "statement"->"Для изменения используй delta полей facts, не statement";
            case "length"->"Сократи суммарный текст полей facts до 1000 знаков";
            case "rule"->"Для правила нужны только facts.rule (TABLE или MACHINE) и объект facts.spec";
            case "spec"->"facts.spec · проверь комбинации входов, результаты и примеры";
            case "specsize"->"facts.spec · максимум 1170 символов";
            case "required"->"При key=true обязательно required=true";
            case "request"->"Для GET и DELETE facts.request должно быть -";
            case "response"->"Для 204 facts.response должно быть -";
            case "operation"->"facts.operation должно совпасть с operationId узла";
            case "header"->"Убери служебные сообщения из title и summary";
            case "graph"->"G/1 · новый узел [+,id,kind,title,links,facts,extra?], file только в extra";
            case "patch"->"G/1 · проверь операцию ~ или -, ID, изменённые поля, add и drop";
            case "ruleedit"->"В spec меняй только rows и examples, укажи уникальную строку, старый и новый результат";
            case "sourceedit"->"facts.source · пары [до,после] по уникальным непересекающимся фрагментам исходника";
            case "delta"->"Передай только изменённые исходные ключи facts, без statement";
            case "links"->"Измени links только через add новых и drop существующих ID без повторов и самоссылок";
            case "unit"->"UNIT/1 · в facts только unitTest, scenario и source. Обычный IMPLEMENTATION передай отдельно";
            case "scenario"->"facts.scenario · нужен ID сценария из принятого тест-плана";
            case "testpath"->"facts.unitTest · путь src/test/java/…/NameTest.java до 160 знаков";
            case "file"->"file · укажи проверяемый исходник src/main/java/…/Name.java вне facts";
            case "source"->"facts.source · нужна строка с исходником JUnit 5";
            case "java"->"Проверь синтаксис и глубину вложенности Java";
            case "class"->"Имя класса в facts.source должно совпасть с именем файла unitTest";
            case "disabled"->"Нужен исполняемый класс теста без abstract и @Disabled";
            case "test"->"В facts.source нужен метод с @Test";
            case "method"->"Метод @Test должен быть void с телом, без private, static и @Disabled";
            case "duplicate"->"Имена тестовых методов должны быть уникальны";
            case "mvc"->"Вызови perform на MockMvc для проверяемого контроллера. Используй @WebMvcTest(ИмяКонтроллера.class) или standaloneSetup(new ИмяКонтроллера(...)) и andExpect";
            case "noassert"->"В методе @Test нет распознанной проверки. Сохрани результат вызова класса из file и проверь его через assertEquals либо используй MockMvc.perform(...).andExpect(...)";
            case "assert"->"Каждая проверка должна использовать результат вызова проверяемого класса или цепочку MockMvc.perform(...).andExpect(...)";
            case "cases"->"Для генерации теста нужны только unitTest, scenario, method, cases. Первая строка cases должна начинаться с ID scenario";
            case "row"->"facts.cases · до 20 строк [SCN_ID,[до 12 аргументов],результат]";
            case "literal"->"В cases допустимы int, boolean и однострочные строки до 200 знаков. Для сложных типов передай source";
            case "identifier"->"Имена метода и классов должны быть допустимыми идентификаторами Java";
            case "package"->"Для cases помести unitTest в тот же пакет, что и исходник";
            case "collision"->"Конфликт пути или ID теста. Не дублируй тесты, уже добавленные сервером";
            case "coverage"->"Сверь сценарии тест-плана, имена методов и покрытие проверяемых Java-файлов";
            case "attach"->"Сохрани исходник UNIT/1 и связи AUTOTEST с покрытыми сценариями";
            default->"Проверь поля facts текущего типа объекта";
        };
    }
}
