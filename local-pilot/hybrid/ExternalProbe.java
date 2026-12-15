package org.sdd.orchestrator.bpmn;

/** Verify interoperability and refusal of altered, expired or self-signed decisions. */
public class ExternalProbe {
    public static void main(String[] args) {
        String ci=args[0],key=args[1],challenge=args[2],base=args[3],head=args[4],artifact=args[5],ref=args[6],sig=args[8];
        long issued=Long.parseLong(args[7]);
        if(!HandoffProof.verifyExternal(ci,key,challenge,base,head,artifact,ref,issued,sig,issued)
           || HandoffProof.verifyExternal(key,key,challenge,base,head,artifact,ref,issued,sig,issued)
           || HandoffProof.verifyExternal(ci,key,challenge,base,head,artifact+"!",ref,issued,sig,issued)
           || HandoffProof.verifyExternal(ci,key,challenge,base,head,artifact,ref+"1",issued,sig,issued)
           || HandoffProof.verifyExternal(ci,key,challenge,base,head,artifact,ref,issued,sig,issued+604801))
            throw new AssertionError("Incorrect external decision");
    }
}
