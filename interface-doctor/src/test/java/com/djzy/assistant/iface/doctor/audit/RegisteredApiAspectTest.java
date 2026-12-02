package com.djzy.assistant.iface.doctor.audit;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.djzy.assistant.common.api.ApiEnvelope;
import com.djzy.assistant.common.api.CallerInfo;
import com.djzy.assistant.iface.doctor.catalog.RegisteredRouteCatalog;
import com.djzy.assistant.iface.doctor.service.EndpointIdentityMismatchException;
import java.util.Map;
import java.util.Optional;
import org.aspectj.lang.ProceedingJoinPoint;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

class RegisteredApiAspectTest {
    @Test
    void 目录尚未就绪时不执行带注解的业务接口() throws Throwable {
        var catalog = mock(RegisteredRouteCatalog.class);
        var auditor = mock(DoctorAccessAuditor.class);
        var call = mock(ProceedingJoinPoint.class);
        var request = new MockHttpServletRequest("POST", "/doctor/list");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        try {
            when(catalog.find("/doctor/list")).thenReturn(Optional.empty());
            when(call.getArgs()).thenReturn(new Object[] {
                    new ApiEnvelope<>(new CallerInfo("alice", "req", "trace", null, null), Map.of())});
            assertThrows(EndpointIdentityMismatchException.class, () -> new RegisteredApiAspect(catalog, auditor).around(call));
            verify(call, never()).proceed();
        } finally {
            RequestContextHolder.resetRequestAttributes();
        }
    }
}
