package org.sdd.orchestrator.bpmn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.sdd.common.ApiError;
import java.util.*;

/** Only server-owned paths and expectations enter the audit and the next prompt. */
final class AssemblyFormat {
    private AssemblyFormat(){}
    private static final String PREFIX="bpmn-assembly-object-format-";
    private static final Map<String,String> RULES=Map.ofEntries(
        Map.entry("batch","batches · массив из 1–4 объектов без соседних данных кроме done и next, весь ответ до 12000 знаков"),
        Map.entry("frame","ожидается непустой JSON-объект порции с данными"),
        Map.entry("nested","вложенный batches запрещён, перенеси порции в общий массив batches"),
        Map.entry("control","противоречивый done, укажи один логический done на уровне ответа"),
        Map.entry("longpiece","слишком длинный заголовок piece, сократи before до уникального фрагмента"),
        Map.entry("object","Ожидается объект JSON с именованными полями"),
        Map.entry("fields","Оставь только разрешённые поля текущей порции"),
        Map.entry("mode","Для новой редакции используй meta, для правок fields и resolutions. Удали маркеры $part"),
        Map.entry("id","nodes[].id или resolutions[].id · непустая строка до 256 знаков"),
        Map.entry("name","file · относительный путь до 160 знаков, разделитель /, без . и .. в качестве каталога"),
        Map.entry("filename","file · укажи непустой относительный путь"),
        Map.entry("before","before · непустой уникальный фрагмент исходного файла"),
        Map.entry("filetext","files · значение по пути должно быть непустой строкой с текстом файла"),
        Map.entry("title","title · непустая строка заголовка"),
        Map.entry("summary","summary · непустая строка описания"),
        Map.entry("apichange","apiChange · непустая строка признака изменения API"),
        Map.entry("value","Значение поля должно быть непустой строкой"),
        Map.entry("files","files · объект с путями в ключах и текстами в значениях"),
        Map.entry("json","files или chunks · для файла .json передай sections с массивом path и значением value"),
        Map.entry("open","files · файл уже начат, продолжи через chunks без повторения начала"),
        Map.entry("closed","chunks.file · этот файл уже завершён, не отправляй его повторно"),
        Map.entry("last","chunks.last · логическое true или false"),
        Map.entry("chunk","chunks.text · непустая строка продолжения файла"),
        Map.entry("length","chunks.text · суммарная длина файла превышает лимит артефакта"),
        Map.entry("route","sections · нужны file с расширением .json, value и массив path из 1–16 непустых ключей"),
        Map.entry("parent","sections.path · промежуточный ключ должен вести к объекту"),
        Map.entry("append","sections.append · логическое значение, true допустимо только для массива"),
        Map.entry("pointer","replacements · нужен существующий файл .json исходной редакции, JSON Pointer и value либо fromDraft=true"),
        Map.entry("edit","textEdits · исходный файл кроме .json, уникальный непустой before и отличная от него строка after"),
        Map.entry("ranges","textEdits · не более 128 замен на файл, без перекрытий и пустого итогового файла"),
        Map.entry("keep","keepOriginal · только для импортированного черновика без других правок того же файла"),
        Map.entry("count","Превышено допустимое число файлов или узлов, не повторяй готовые объекты"),
        Map.entry("piece","piece · передай только ожидаемый index, непустой text и логическое last. Для замены file и before укажи только при index=0"),
        Map.entry("plan","В старой попытке причина ошибки planRows не уточнена. Для автотестов пропусти planRows, сразу передай AUTOTEST с links на сценарии и файлы. На остальных этапах также пропусти planRows."),
        Map.entry("plan-patch","При доработке пропусти planRows, передай только изменения"),
        Map.entry("plan-shape","Нужны четыре строки [ID результата, ID входа, уровень, вариант]. Для автотестов пропусти planRows"),
        Map.entry("plan-id","Первое поле — ID результата по [A-Z][A-Z0-9_]{2,63}, без пути и префикса"),
        Map.entry("plan-ref","Второе поле — один ID входа по [A-Z][A-Z0-9_]{2,63}, без пути и префикса. Только для ТЗ допустим дефис"),
        Map.entry("plan-level","Третье поле — уровень, непустая строка до 100 знаков без переносов и управляющих символов"),
        Map.entry("plan-variant","Четвёртое поле — вариант, непустая строка до 100 знаков без переносов и управляющих символов"),
        Map.entry("plan-conflict","Повторный ID результата с другими данными. Сохрани прежнюю строку, дополнительные связи укажи в nodes.links"),
        Map.entry("plan-limit","Превышено допустимое число строк плана"),
        Map.entry("coverage","nodes.links · добавь ссылку из сохранённой строки nextRows"),
        Map.entry("cases","caseGroups · только test-plan без nodes, массив [ссылка,дано,[[ID,название,когда,тогда]]]"),
        Map.entry("stage","stage_objects · до 16 порций по 3500 символов, без done=true"),
        Map.entry("done","done · логическое true или false")
    );
    static ApiError error(String rule){return ApiError.invalid(PREFIX+rule);}
    static void require(boolean valid,String rule){if(!valid)throw error(rule);}
    static ApiError located(ApiError error,int batch,String field,int index){
        String code=error.code();
        if(!code.startsWith(PREFIX)&&!code.equals("bpmn-assembly-object-fields"))return error;
        String suffix="-at-"+batch+"-"+field+"-"+index;
        return code.length()+suffix.length()<=100?ApiError.invalid(code+suffix):error;
    }
    static String hint(String code){
        if(code!=null&&code.startsWith("bpmn-assembly-object-")&&code.contains("-at-")){
            String[] parts=code.split("-at-",2);
            if(parts[1].matches("[0-9]{1,2}-[a-z]{1,20}-[0-9]{1,6}")){
                var location=parts[1].split("-");
                String field=switch(location[1]){case "textedits"->"textEdits";case "planrows"->"planRows";default->location[1];};
                return "Порция "+location[0]+", "+field+"["+location[2]+"] · "+hint(parts[0]);
            }
        }
        if(code==null)return "";
        if("bpmn-assembly-object-facts".equals(code))return "В этой попытке точное поле не записано. При повторе агент получит правила для текущего этапа и сохранённых объектов.";
        if(FactIssue.matches(code))return FactIssue.hint(code);
        if(code.equals("bpmn-assembly-object-format"))return "Проверь files (путь → текст), chunks (file, text, last), sections для JSON. Не повторяй закрытые файлы. Верни одну порцию с логическим done.";
        if(code.equals("bpmn-assembly-object-piece"))return RULES.get("piece");
        if(code.equals("bpmn-assembly-object-end"))return RULES.get("done");
        if(code.equals("bpmn-assembly-object-fields"))return RULES.get("fields");
        if(!code.startsWith(PREFIX))return "";
        String key=code.substring(PREFIX.length());
        if(key.startsWith("plan-")&&RULES.containsKey(key))return RULES.get(key)+". Теперь пропусти planRows и передай данные артефакта напрямую.";
        return RULES.getOrDefault(key,switch(key){
            case "nodes","resolutions","sections","replacements","textedits","chunks" ->
                (key.equals("textedits")?"textEdits":key)+" · ожидается массив записей";
            default -> "";
        });
    }
    private static void flag(JsonNode node,String key){
        if(node instanceof ObjectNode item&&item.path(key).isTextual()){
            String value=item.path(key).textValue();
            if("true".equals(value)||"false".equals(value))item.put(key,Boolean.parseBoolean(value));
        }
    }
    static boolean normalize(ObjectNode batch){
        // Transport metadata only. Never traverse a file, JSON section or user facts.
        boolean retired=batch.remove("planRows")!=null;
        flag(batch,"done");
        flag(batch.path("piece"),"last");
        for(String key:List.of("chunks","sections","replacements")){
            String field=switch(key){case "chunks"->"last";case "sections"->"append";default->"fromDraft";};
            JsonNode group=batch.path(key);
            if(group.isObject())flag(group,field);
            else if(group.isArray())group.forEach(row->flag(row,field));
        }
        // Convert only a complete list of unique file/text pairs. Never guess on duplicates.
        if(batch.get("files") instanceof com.fasterxml.jackson.databind.node.ArrayNode list&&!list.isEmpty()){
            var files=batch.objectNode();
            for(var row:list){
                if(!row.isObject()||row.size()!=2||!row.path("file").isTextual()||!row.path("text").isTextual()||
                    files.has(row.path("file").asText()))return retired;
                files.set(row.get("file").asText(),row.get("text"));
            }
            batch.set("files",files);
        }
        return retired;
    }
}
