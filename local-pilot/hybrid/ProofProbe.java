package org.sdd.orchestrator.bpmn;

/** Standalone interoperability check for the exact production verifier. */
public class ProofProbe {
    public static void main(String[] args) {
        String key=args[0], challenge=args[1], base=args[2], head=args[3], artifact=args[4], sig=args[6];
        long issued=Long.parseLong(args[5]);
        if (!HandoffProof.verify(key,challenge,base,head,artifact,issued,sig,issued)
            || HandoffProof.verify(key,challenge,base,head,artifact+"!",issued,sig,issued)
            || HandoffProof.verify(key,"f".repeat(64),base,head,artifact,issued,sig,issued)
            || HandoffProof.verify(key,challenge,base,head,artifact,issued,sig,issued+901)
            || HandoffProof.verify(key,challenge,head,base,artifact,issued,sig,issued)
            || HandoffProof.verify(key,challenge,base,head,artifact,issued,"?",issued)) {
            throw new AssertionError("Unexpected attestation decision");
        }
    }
}
