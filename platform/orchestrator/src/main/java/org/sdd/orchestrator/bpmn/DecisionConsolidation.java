package org.sdd.orchestrator.bpmn;

import java.util.*;
import org.sdd.orchestrator.bpmn.BpmnCollectiveReview.Issue;

/** One review plan only. Preserve every source in the journal and send each
 * recommendation once to the owner, separately from technical follow-up. */
final class DecisionConsolidation {
    private DecisionConsolidation(){}
    record Source(String sourceTaskId,String id){}
    record Subject(String target,String topic,String legacyObservation){}
    record Option(String recommendation,List<String> roles,List<String> ids,List<String> observations,List<String> severities){}
    record Question(String target,String topic,List<Option> options){}
    record Packet(List<Question> questions,List<Issue> technical){}

    static Source source(Issue i){return new Source(i.sourceTaskId(),i.id());}

    static Packet prepare(List<Issue> decisions,List<Issue> issues){
        var refs=new HashSet<Source>();
        var subjects=new LinkedHashMap<Subject,Map<String,List<Issue>>>();
        for(var item:decisions){
            refs.add(source(item));
            // Without a topic do not force unrelated decisions on the same document into one answer.
            var subject=new Subject(item.target(),item.topic(),item.topic().isBlank()?item.observation().strip():"");
            subjects.computeIfAbsent(subject,k->new LinkedHashMap<>())
                .computeIfAbsent(item.recommendation().strip(),k->new ArrayList<>()).add(item);
        }
        var questions=new ArrayList<Question>();
        subjects.forEach((subject,options)->{
            var proposals=new ArrayList<Option>();
            options.forEach((text,rows)->proposals.add(new Option(text,
                rows.stream().map(Issue::from).distinct().toList(),rows.stream().map(Issue::id).distinct().toList(),
                rows.stream().map(Issue::observation).distinct().toList(),rows.stream().map(Issue::severity).distinct().toList())));
            questions.add(new Question(subject.target(),subject.topic(),List.copyOf(proposals)));
        });
        return new Packet(List.copyOf(questions),issues.stream().filter(i->!refs.contains(source(i))).toList());
    }
}
