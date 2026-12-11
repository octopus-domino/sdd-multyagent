package org.sdd.orchestrator.bpmn;

import java.util.Map;
import java.util.Set;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.sdd.common.Access;
import org.sdd.common.ApiError;
import org.springframework.mock.web.MockHttpServletRequest;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BpmnRoleControllerTest {
    @Test void roleReadbackRequiresMatchingTeamAndPermission(){
        var access=mock(Access.class);
        var teams=mock(KaneoTeamDirectory.class);
        var product=mock(BpmnProductService.class);
        var request=new MockHttpServletRequest();
        when(product.scope()).thenReturn("demo");
        when(product.team()).thenReturn("team-a");
        when(product.rolePassports()).thenReturn(Map.of("teamId","team-a"));
        var controller=new BpmnRoleController(access,teams,product);
        when(access.authenticate(any(HttpServletRequest.class))).thenReturn(new Access.Identity("reader","demo",Set.of("read")));
        assertThrows(ApiError.class,()->controller.list("team-a",request));
        var authorized=new Access.Identity("operator","demo",Set.of("read","roles:read"));
        when(access.authenticate(any(HttpServletRequest.class))).thenReturn(authorized);
        assertThrows(ApiError.class,()->controller.list("team-b",request));
        verify(product,never()).rolePassports();
        assertEquals("team-a",controller.list("team-a",request).get("teamId"));
        verify(teams).require(authorized,"team-a",false);
        verify(product).rolePassports();
    }
}
