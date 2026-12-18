package org.sdd.orchestrator.bpmn;

import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;

/** End-to-end wall clock minus intervals occupied exclusively by human work.
 * Includes queues, downtime, budget stops and recovery. No inference from token rates. */
final class RunClock {
    private RunClock(){}
    record Span(long begin,long end,boolean human){}
    public record Summary(long elapsedMs,long humanOnlyMs,long automaticMs,int decisions){}
    private record Point(long time,int people,int machines){}
    static Summary compute(long start,long finish,List<Span> spans){
        if(spans.isEmpty()||finish<start)return null;
        var points=new ArrayList<Point>();
        int decisions=0;
        for(var s:spans){
            if(s.begin()<start||s.end()>finish||s.end()<s.begin())return null;
            int p=s.human()?1:0;
            decisions+=p;
            points.add(new Point(s.begin(),p,1-p));
            points.add(new Point(s.end(),-p,p-1));
        }
        points.sort(Comparator.comparingLong(Point::time));
        long last=start,human=0;
        int people=0,machines=0;
        for(var point:points){
            if(people>0&&machines==0)human+=point.time()-last;
            people+=point.people();machines+=point.machines();last=point.time();
        }
        return new Summary(finish-start,human,finish-start-human,decisions);
    }
    private record Sample(long start,long end,Span span){}
    static Summary read(JdbcTemplate db,String scope,String team,UUID run){
        var rows=db.query("""
            SELECT i.created_at,i.updated_at,w.created_at,w.updated_at,w.executor_kind
            FROM orchestration.bpmn_instance i
            JOIN orchestration.bpmn_work_order w ON (w.scope,w.team_id,w.instance_id)=(i.scope,i.team_id,i.id)
            WHERE i.scope=? AND i.team_id=? AND i.id=? AND i.state='ENDED' AND w.state IN ('COMPLETE','CANCELLED')
            """,(rs,n)->new Sample(rs.getTimestamp(1).getTime(),rs.getTimestamp(2).getTime(),
                new Span(rs.getTimestamp(3).getTime(),rs.getTimestamp(4).getTime(),"HUMAN".equals(rs.getString(5)))),scope,team,run);
        if(rows.isEmpty())return null;
        return compute(rows.getFirst().start(),rows.getFirst().end(),rows.stream().map(Sample::span).toList());
    }
}
