package com.kbqa.kb;

import com.kbqa.kb.entity.KnowledgeSpace;
import com.kbqa.kb.entity.SpaceMember;
import com.kbqa.kb.repository.KnowledgeSpaceRepository;
import com.kbqa.kb.repository.SpaceMemberRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class PermissionServiceTest {

    private PermissionService permissionService;
    private KnowledgeSpaceRepository spaceRepo;
    private SpaceMemberRepository memberRepo;

    @BeforeEach
    void setUp() {
        spaceRepo = mock(KnowledgeSpaceRepository.class);
        memberRepo = mock(SpaceMemberRepository.class);
        permissionService = new PermissionService(spaceRepo, memberRepo);

        when(spaceRepo.findById(any())).thenReturn(Optional.empty());
    }

    @Test
    void publicSpaceReadableByAnyone() {
        KnowledgeSpace space = new KnowledgeSpace("Public", "test");
        space.setVisibility("public");
        ReflectionTestUtils.setField(space, "id", "space-001");
        when(spaceRepo.findById("space-001")).thenReturn(Optional.of(space));

        assertTrue(permissionService.canRead("space-001", null));
        assertTrue(permissionService.canRead("space-001", "user-001"));
    }

    @Test
    void privateSpaceRequiresMembership() {
        KnowledgeSpace space = new KnowledgeSpace("Private", "test");
        space.setVisibility("team");
        ReflectionTestUtils.setField(space, "id", "space-001");
        when(spaceRepo.findById("space-001")).thenReturn(Optional.of(space));
        when(memberRepo.findBySpaceIdAndUserId("space-001", "user-001"))
                .thenReturn(Optional.empty());

        assertFalse(permissionService.canRead("space-001", "user-001"));
        assertFalse(permissionService.canRead("space-001", null));
    }

    @Test
    void memberCanRead() {
        KnowledgeSpace space = new KnowledgeSpace("Team", "test");
        space.setVisibility("team");
        ReflectionTestUtils.setField(space, "id", "space-001");
        when(spaceRepo.findById("space-001")).thenReturn(Optional.of(space));

        SpaceMember member = new SpaceMember("space-001", "user-001", "reader");
        when(memberRepo.findBySpaceIdAndUserId("space-001", "user-001"))
                .thenReturn(Optional.of(member));

        assertTrue(permissionService.canRead("space-001", "user-001"));
        assertFalse(permissionService.canWrite("space-001", "user-001"));
    }

    @Test
    void deniedMemberCannotDiscoverOrRead() {
        KnowledgeSpace space = new KnowledgeSpace("Admin only", "test");
        space.setVisibility("team");
        ReflectionTestUtils.setField(space, "id", "space-001");
        when(spaceRepo.findById("space-001")).thenReturn(Optional.of(space));

        SpaceMember member = new SpaceMember("space-001", "user-001", "denied");
        when(memberRepo.findBySpaceIdAndUserId("space-001", "user-001"))
                .thenReturn(Optional.of(member));

        // D-06-1：显式 denied 优先，不能发现、不能读、不能写
        assertFalse(permissionService.canDiscover("space-001", "user-001"));
        assertFalse(permissionService.canRead("space-001", "user-001"));
        assertFalse(permissionService.canWrite("space-001", "user-001"));
        assertFalse(permissionService.canAdmin("space-001", "user-001"));
    }

    @Test
    void deniedMemberOfPublicSpaceIsStillBlocked() {
        KnowledgeSpace space = new KnowledgeSpace("Public", "test");
        space.setVisibility("public");
        ReflectionTestUtils.setField(space, "id", "space-001");
        when(spaceRepo.findById("space-001")).thenReturn(Optional.of(space));
        when(memberRepo.findBySpaceIdAndUserId("space-001", "user-001"))
                .thenReturn(Optional.of(new SpaceMember("space-001", "user-001", "denied")));

        // D-06-1：denied 优先于 public
        assertFalse(permissionService.canRead("space-001", "user-001"));
        assertFalse(permissionService.canDiscover("space-001", "user-001"));
        // 没有成员记录的其它用户仍可按 public 读取
        when(memberRepo.findBySpaceIdAndUserId("space-001", "user-002"))
                .thenReturn(Optional.empty());
        assertTrue(permissionService.canRead("space-001", "user-002"));
    }

    @Test
    void writerCanWrite() {
        KnowledgeSpace space = new KnowledgeSpace("Team", "test");
        space.setVisibility("team");
        ReflectionTestUtils.setField(space, "id", "space-001");
        when(spaceRepo.findById("space-001")).thenReturn(Optional.of(space));

        SpaceMember member = new SpaceMember("space-001", "user-001", "writer");
        when(memberRepo.findBySpaceIdAndUserId("space-001", "user-001"))
                .thenReturn(Optional.of(member));

        assertTrue(permissionService.canWrite("space-001", "user-001"));
        assertFalse(permissionService.canAdmin("space-001", "user-001"));
    }

    @Test
    void adminCanAdmin() {
        KnowledgeSpace space = new KnowledgeSpace("Team", "test");
        space.setVisibility("team");
        ReflectionTestUtils.setField(space, "id", "space-001");
        when(spaceRepo.findById("space-001")).thenReturn(Optional.of(space));

        SpaceMember member = new SpaceMember("space-001", "user-001", "admin");
        when(memberRepo.findBySpaceIdAndUserId("space-001", "user-001"))
                .thenReturn(Optional.of(member));

        assertTrue(permissionService.canAdmin("space-001", "user-001"));
        assertTrue(permissionService.canWrite("space-001", "user-001"));
        assertTrue(permissionService.canRead("space-001", "user-001"));
    }

    @Test
    void addMemberInvalidRoleFails() {
        assertThrows(IllegalArgumentException.class,
                () -> permissionService.addMember("space-001", "user-001", "superuser"));
    }

    @Test
    void addMemberUpdatesExistingRole() {
        SpaceMember existing = new SpaceMember("space-001", "user-001", "reader");
        when(memberRepo.findBySpaceIdAndUserId("space-001", "user-001"))
                .thenReturn(Optional.of(existing));
        when(memberRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));

        SpaceMember result = permissionService.addMember("space-001", "user-001", "admin");
        assertEquals("admin", result.getRole());
    }

    @Test
    void nonexistentSpaceReturnsFalse() {
        when(spaceRepo.findById("nonexistent")).thenReturn(Optional.empty());
        assertFalse(permissionService.canRead("nonexistent", "user-001"));
    }
}
