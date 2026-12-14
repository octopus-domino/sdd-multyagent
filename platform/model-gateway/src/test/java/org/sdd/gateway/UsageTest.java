package org.sdd.gateway;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class UsageTest {
    @Test void onlyValidCountersPass(){
        var mapper=new ObjectMapper();
        var out=mapper.createObjectNode();
        var usage=mapper.createObjectNode().put("input_tokens",120).put("output_tokens",10)
            .put("cached_input_tokens",90).put("raw","secret");
        GatewayController.copyUsage(usage,out);
        assertEquals(3,out.path("usage").size());
        assertEquals(90,out.at("/usage/cached_input_tokens").asInt());
        assertFalse(out.toString().contains("secret"));
        GatewayController.copyUsage(usage.put("cached_input_tokens",121),out);
        assertFalse(out.path("usage").has("cached_input_tokens"));
        GatewayController.copyUsage(usage.put("input_tokens",-1),out.removeAll());
        assertFalse(out.has("usage"));
    }
}
