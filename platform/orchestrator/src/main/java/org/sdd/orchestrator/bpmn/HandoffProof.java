package org.sdd.orchestrator.bpmn;

import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.HexFormat;
import java.util.UUID;

/** Detached Ed25519 attestation. The private key belongs only to the independent CI runner. */
final class HandoffProof {
    private HandoffProof() {}

    static String digest(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static String challenge(String scope, String team, UUID run, String task, String input,
                            String stage, String actor, String nonce) {
        var data = new StringBuilder("sdd-handoff-v1");
        for (String part : new String[]{scope, team, run.toString(), task, input, stage, actor, nonce}) {
            data.append(':').append(digest(part));
        }
        return digest(data.toString());
    }

    static boolean verify(String publicKey, String challenge, String base, String head,
                          String artifact, long issued, String signature, long now) {
        if (issued < now - 900 || issued > now + 30 || base.equals(head)
            || !base.matches("[0-9a-f]{40}|[0-9a-f]{64}") || head.length() != base.length()
            || !head.matches("[0-9a-f]+") || !challenge.matches("[0-9a-f]{64}")) return false;
        String message = String.join("\n", "sdd-ci-v1", challenge, base, head, digest(artifact),
            Long.toString(issued), "PASS");
        return signed(publicKey,message,signature);
    }

    private static PublicKey decode(String key) throws GeneralSecurityException {
        return KeyFactory.getInstance("Ed25519").generatePublic(
            new X509EncodedKeySpec(Base64.getDecoder().decode(key)));
    }

    static boolean independent(String ciKey, String externalKey) {
        if(ciKey==null||ciKey.isBlank()||externalKey==null||externalKey.isBlank())return false;
        try {
            return !decode(ciKey).equals(decode(externalKey));
        } catch (GeneralSecurityException | IllegalArgumentException rejected) {
            return false;
        }
    }

    static boolean verifyExternal(String ciKey, String externalKey, String challenge, String base,
            String head, String artifact, String reference, long issued, String signature, long now) {
        if (!independent(ciKey,externalKey) || issued < now - 7*86400 || issued > now + 30 ||
                reference == null || !reference.matches("[A-Za-z0-9][A-Za-z0-9._/-]{0,119}")) return false;
        String message = String.join("\n", "sdd-external-v1", challenge, base, head, digest(artifact),
            reference, Long.toString(issued), "APPROVE");
        return signed(externalKey,message,signature);
    }

    private static boolean signed(String publicKey,String message,String signature) {
        if(signature==null)return false;
        try {
            var decoder = Base64.getDecoder();
            var key = decode(publicKey);
            var verifier = Signature.getInstance("Ed25519");
            verifier.initVerify(key);
            verifier.update(message.getBytes(StandardCharsets.UTF_8));
            return verifier.verify(decoder.decode(signature));
        } catch (GeneralSecurityException | IllegalArgumentException rejected) {
            return false;
        }
    }
}
