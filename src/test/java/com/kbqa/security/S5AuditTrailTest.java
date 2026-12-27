package com.kbqa.security;

import com.kbqa.audit.LogSanitizer;
import com.kbqa.audit.SecurityAuditLog;
import com.kbqa.audit.SecurityAuditRepository;
import com.kbqa.audit.SecurityAuditService;
import com.kbqa.kb.KnowledgeBaseController;
import com.kbqa.kb.KnowledgeBaseService;
import com.kbqa.kb.PermissionService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * S5-AC-05 审计与脱敏：actor/action/resource/outcome/requestId 齐全，detail 不含凭据与个人资料。
 */
class S5AuditTrailTest {

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void auditRecordCapturesActorRequestIdAndSanitizedDetail() {
        SecurityAuditRepository repo = mock(SecurityAuditRepository.class);
        when(repo.save(any())).thenAnswer(inv -> inv.getArgument(0));
        SecurityAuditService audit = new SecurityAuditService(repo);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("admin-1", "n/a", List.of()));

        SecurityAuditLog entry = audit.record("ADD_MEMBER", "SPACE", "space-1",
                SecurityAuditService.OUTCOME_SUCCESS,
                "target=user-2, key=sk-live-abcdef123456, mail=a@b.com, phone=13812345678");

        assertThat(entry.getActor()).isEqualTo("admin-1");
        assertThat(entry.getAction()).isEqualTo("ADD_MEMBER");
        assertThat(entry.getResourceType()).isEqualTo("SPACE");
        assertThat(entry.getResourceId()).isEqualTo("space-1");
        assertThat(entry.getOutcome()).isEqualTo("SUCCESS");
        assertThat(entry.getRequestId()).isNotBlank();
        assertThat(entry.getDetail())
                .doesNotContain("sk-live", "a@b.com", "13812345678")
                .contains("target=user-2");
    }

    @Test
    void sanitizerRedactsTokensKeysEmailsAndLongNumbers() {
        String raw = "Authorization: Bearer abc.def.ghi api_key=SECRET123 sk-proj-XXXXXXXXXX "
                + "user@example.com 13900001111";
        String redacted = LogSanitizer.redact(raw);

        assertThat(redacted).doesNotContain("abc.def.ghi", "SECRET123", "sk-proj-XXXXXXXXXX",
                "user@example.com", "13900001111");
        assertThat(redacted).contains("Bearer ***", "api_key=***", "sk-***", "***@***");
    }

    @Test
    void deniedMemberOperationIsAuditedWithDeniedOutcome() {
        SecurityAuditRepository repo = mock(SecurityAuditRepository.class);
        when(repo.save(any())).thenAnswer(inv -> inv.getArgument(0));
        SecurityAuditService audit = new SecurityAuditService(repo);
        PermissionService permissions = mock(PermissionService.class);
        when(permissions.canAdmin("space-1", "reader-1")).thenReturn(false);
        KnowledgeBaseController controller = new KnowledgeBaseController(
                mock(KnowledgeBaseService.class), permissions, audit);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("reader-1", "n/a", List.of()));

        assertThatThrownBy(() -> controller.addMember("space-1", Map.of("userId", "user-2", "role", "admin")))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(error -> assertThat(((ResponseStatusException) error).getStatusCode())
                        .isEqualTo(HttpStatus.FORBIDDEN));

        verify(repo).save(argThat(entry ->
                "ADD_MEMBER".equals(entry.getAction())
                        && "DENIED".equals(entry.getOutcome())
                        && "reader-1".equals(entry.getActor())));
    }
}
