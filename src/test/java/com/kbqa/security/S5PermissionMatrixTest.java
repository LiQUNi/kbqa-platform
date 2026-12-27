package com.kbqa.security;

import com.kbqa.kb.KbQaController;
import com.kbqa.kb.KbQaService;
import com.kbqa.kb.KnowledgeBaseController;
import com.kbqa.kb.KnowledgeBaseService;
import com.kbqa.kb.PermissionService;
import com.kbqa.kb.entity.KbMessage;
import com.kbqa.kb.entity.KnowledgeSpace;
import com.kbqa.kb.entity.SpaceMember;
import com.kbqa.kb.repository.ChunkRepository;
import com.kbqa.kb.repository.DocumentRepository;
import com.kbqa.kb.repository.DocumentVersionRepository;
import com.kbqa.kb.repository.KbMessageRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * S5-AC-01 权限矩阵：双账号 + 直接 ID（空间/文档/消息/会话），全部在服务端判定。
 *
 * <p>覆盖 D-06-1～4、6～7、10：不能靠前端隐藏按钮，也不能靠“猜不到 ID”。
 */
class S5PermissionMatrixTest {

    private static final String USER_A = "user-a";
    private static final String USER_B = "user-b";
    private static final String SPACE_A = "space-a";
    private static final String SPACE_B = "space-b";

    private PermissionService permissions;
    private KnowledgeBaseService kbService;
    private KbQaService qaService;
    private KbMessageRepository messageRepo;
    private KnowledgeBaseController kbController;
    private KbQaController qaController;

    @BeforeEach
    void setUp() {
        permissions = mock(PermissionService.class);
        kbService = mock(KnowledgeBaseService.class);
        qaService = mock(KbQaService.class);
        messageRepo = mock(KbMessageRepository.class);
        kbController = new KnowledgeBaseController(kbService, permissions,
                mock(com.kbqa.audit.SecurityAuditService.class));
        qaController = new KbQaController(qaService, permissions, mock(DocumentRepository.class),
                mock(DocumentVersionRepository.class), mock(ChunkRepository.class), messageRepo);
        authenticate(USER_A);
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void spaceReadAndDocumentsRequireCanRead() {
        when(permissions.canRead(SPACE_B, USER_A)).thenReturn(false);

        assertForbidden(() -> kbController.getSpace(SPACE_B));
        assertForbidden(() -> kbController.listDocuments(SPACE_B));
        assertForbidden(() -> kbController.search(SPACE_B, "退款", 5, null, null));
        assertForbidden(() -> qaController.ask(SPACE_B, Map.of("question", "退款怎么收？"), null));
    }

    @Test
    void uploadAndRollbackRequireWrite() {
        when(permissions.canWrite(SPACE_A, USER_A)).thenReturn(false);
        when(kbService.findDocumentSpaceId("doc-a")).thenReturn(Optional.of(SPACE_A));
        when(permissions.canRead(SPACE_A, USER_A)).thenReturn(true);

        assertForbidden(() -> kbController.rollback("doc-a", 1));
        assertForbidden(() -> kbController.uploadDocument(SPACE_A,
                new org.springframework.mock.web.MockMultipartFile("file", "a.md", "text/markdown",
                        "内容".getBytes()), null));
    }

    @Test
    void reconcileAndMemberOpsRequireAdmin() {
        when(permissions.canAdmin(SPACE_A, USER_A)).thenReturn(false);

        assertForbidden(() -> kbController.reconcile(SPACE_A, true));
        assertForbidden(() -> kbController.addMember(SPACE_A, Map.of("userId", USER_B, "role", "admin")));
        assertForbidden(() -> kbController.removeMember(SPACE_A, USER_B));
        assertForbidden(() -> qaController.getFeedback(SPACE_A));
    }

    @Test
    void directDocumentIdOfOtherSpaceIsForbidden() {
        when(kbService.findDocumentSpaceId("doc-b")).thenReturn(Optional.of(SPACE_B));
        when(permissions.canRead(SPACE_B, USER_A)).thenReturn(false);

        assertForbidden(() -> kbController.getVersions("doc-b"));
        assertForbidden(() -> kbController.getActiveVersion("doc-b"));
    }

    @Test
    void unknownDocumentIsForbiddenNotRevealingExistence() {
        when(kbService.findDocumentSpaceId("doc-missing")).thenReturn(Optional.empty());

        assertForbidden(() -> kbController.getVersions("doc-missing"));
        assertForbidden(() -> kbController.getActiveVersion("doc-missing"));
        assertForbidden(() -> kbController.rollback("doc-missing", 1));
    }

    @Test
    void converationMessagesRequireOwnerOrAdmin() {
        when(permissions.canRead(SPACE_A, USER_A)).thenReturn(true);
        when(permissions.canAdmin(SPACE_A, USER_A)).thenReturn(false);
        when(qaService.getMessagesForUser(SPACE_A, "conv-b", USER_A, false))
                .thenThrow(new ResponseStatusException(HttpStatus.FORBIDDEN, "无权查看他人会话"));

        assertForbidden(() -> qaController.getMessages(SPACE_A, "conv-b"));
    }

    @Test
    void citationsRequireOwnershipUnlessAdmin() {
        KbMessage others = message("msg-b", SPACE_A, USER_B, "assistant");
        KbMessage mine = message("msg-a", SPACE_A, USER_A, "assistant");
        when(permissions.canRead(SPACE_A, USER_A)).thenReturn(true);
        when(permissions.canAdmin(SPACE_A, USER_A)).thenReturn(false);
        when(messageRepo.findByMessageId("msg-b")).thenReturn(Optional.of(others));
        when(messageRepo.findByMessageId("msg-a")).thenReturn(Optional.of(mine));
        when(qaService.getCitations(anyString())).thenReturn(List.of());

        assertForbidden(() -> qaController.getCitations("msg-b"));
        assertThat(qaController.getCitations("msg-a")).isEmpty();
    }

    @Test
    void adminCanReadOthersCitationsButNotAcrossSpace() {
        KbMessage others = message("msg-b", SPACE_A, USER_B, "assistant");
        when(permissions.canRead(SPACE_A, USER_A)).thenReturn(true);
        when(permissions.canAdmin(SPACE_A, USER_A)).thenReturn(true);
        when(messageRepo.findByMessageId("msg-b")).thenReturn(Optional.of(others));
        when(qaService.getCitations("msg-b")).thenReturn(List.of());

        assertThat(qaController.getCitations("msg-b")).isEmpty();

        when(permissions.canRead(SPACE_B, USER_A)).thenReturn(false);
        KbMessage otherSpace = message("msg-c", SPACE_B, USER_B, "assistant");
        when(messageRepo.findByMessageId("msg-c")).thenReturn(Optional.of(otherSpace));
        assertForbidden(() -> qaController.getCitations("msg-c"));
    }

    @Test
    void feedbackRequiresMessageOwnership() {
        KbMessage others = message("msg-b", SPACE_A, USER_B, "assistant");
        when(permissions.canRead(SPACE_A, USER_A)).thenReturn(true);
        when(messageRepo.findByMessageId("msg-b")).thenReturn(Optional.of(others));

        assertForbidden(() -> qaController.submitFeedback(Map.of(
                "messageId", "msg-b", "spaceId", SPACE_A, "thumbs", "up")));
    }

    @Test
    void memberListHidesDeniedEntriesFromReader() {
        when(permissions.canRead(SPACE_A, USER_A)).thenReturn(true);
        when(permissions.canAdmin(SPACE_A, USER_A)).thenReturn(false);
        when(permissions.listMembers(SPACE_A)).thenReturn(List.of(
                new SpaceMember(SPACE_A, USER_A, "reader"),
                new SpaceMember(SPACE_A, USER_B, "denied")));

        List<Map<String, Object>> readerView = kbController.listMembers(SPACE_A);
        assertThat(readerView).extracting(m -> m.get("userId")).containsExactly(USER_A);

        when(permissions.canAdmin(SPACE_A, USER_A)).thenReturn(true);
        List<Map<String, Object>> adminView = kbController.listMembers(SPACE_A);
        assertThat(adminView).extracting(m -> m.get("userId")).containsExactly(USER_A, USER_B);
    }

    @Test
    void spaceListOnlyContainsDiscoverableSpaces() {
        KnowledgeSpace visible = space(SPACE_A);
        KnowledgeSpace denied = space(SPACE_B);
        when(kbService.listSpaces()).thenReturn(List.of(visible, denied));
        when(permissions.canDiscover(SPACE_A, USER_A)).thenReturn(true);
        when(permissions.canDiscover(SPACE_B, USER_A)).thenReturn(false);
        when(permissions.canRead(any(), any())).thenReturn(true);
        when(permissions.canWrite(any(), any())).thenReturn(false);
        when(permissions.canAdmin(any(), any())).thenReturn(false);
        when(kbService.listDocuments(any())).thenReturn(List.of());

        List<Map<String, Object>> spaces = kbController.listSpaces();
        assertThat(spaces).extracting(m -> m.get("id")).containsExactly(SPACE_A);
    }

    @Test
    void anonymousIsRejectedAtControllerBoundary() {
        SecurityContextHolder.clearContext();
        assertThatThrownBy(() -> kbController.getSpace(SPACE_A))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(error -> assertThat(((ResponseStatusException) error).getStatusCode())
                        .isEqualTo(HttpStatus.UNAUTHORIZED));
    }

    private static void assertForbidden(org.assertj.core.api.ThrowableAssert.ThrowingCallable action) {
        assertThatThrownBy(action)
                .as("越权访问必须 403")
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(error -> {
                    ResponseStatusException exception = (ResponseStatusException) error;
                    assertThat(exception.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
                });
    }

    private static void authenticate(String userId) {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(userId, "n/a", List.of()));
    }

    private static KnowledgeSpace space(String id) {
        KnowledgeSpace space = new KnowledgeSpace("space-" + id, "test");
        ReflectionTestUtils.setField(space, "id", id);
        return space;
    }

    private static KbMessage message(String messageId, String spaceId, String userId, String role) {
        return new KbMessage(spaceId, "conv", messageId, userId, role, "内容", "medium", 0.5);
    }
}
