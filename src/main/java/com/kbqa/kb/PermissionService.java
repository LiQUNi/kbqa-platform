package com.kbqa.kb;

import com.kbqa.kb.entity.KnowledgeSpace;
import com.kbqa.kb.entity.SpaceMember;
import com.kbqa.kb.repository.KnowledgeSpaceRepository;
import com.kbqa.kb.repository.SpaceMemberRepository;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Optional;

@Service
public class PermissionService {

    private final KnowledgeSpaceRepository spaceRepo;
    private final SpaceMemberRepository memberRepo;

    public PermissionService(
            KnowledgeSpaceRepository spaceRepo,
            SpaceMemberRepository memberRepo) {
        this.spaceRepo = spaceRepo;
        this.memberRepo = memberRepo;
    }

    /**
     * 读权限（D-06-1）：显式 {@code denied} 优先于 public。
     *
     * <p>先看成员记录：存在且为 denied → 拒绝；存在且非 denied → 允许；
     * 无成员记录时才回落到空间可见性。这样“公开空间里被拉黑的人”不会被 public 放行。
     */
    public boolean canRead(String spaceId, String userId) {
        KnowledgeSpace space = spaceRepo.findById(spaceId).orElse(null);
        if (space == null) return false;
        if (userId != null && !userId.isBlank()) {
            Optional<SpaceMember> member = memberRepo.findBySpaceIdAndUserId(spaceId, userId);
            if (member.isPresent()) {
                return !"denied".equals(member.get().getRole());
            }
        }
        return "public".equals(space.getVisibility());
    }

    /** 可发现（D-06-1）：denied 成员不应在空间列表里看到该空间。 */
    public boolean canDiscover(String spaceId, String userId) {
        KnowledgeSpace space = spaceRepo.findById(spaceId).orElse(null);
        if (space == null) return false;
        if (userId != null && !userId.isBlank()) {
            Optional<SpaceMember> member = memberRepo.findBySpaceIdAndUserId(spaceId, userId);
            if (member.isPresent()) {
                return !"denied".equals(member.get().getRole());
            }
        }
        return "public".equals(space.getVisibility());
    }

    public boolean canWrite(String spaceId, String userId) {
        if (userId == null || userId.isBlank()) return false;
        Optional<SpaceMember> member = memberRepo.findBySpaceIdAndUserId(spaceId, userId);
        if (member.isEmpty()) return false;
        String role = member.get().getRole();
        return "writer".equals(role) || "admin".equals(role);
    }

    public boolean canAdmin(String spaceId, String userId) {
        if (userId == null || userId.isBlank()) return false;
        Optional<SpaceMember> member = memberRepo.findBySpaceIdAndUserId(spaceId, userId);
        if (member.isEmpty()) return false;
        return "admin".equals(member.get().getRole());
    }

    public SpaceMember addMember(String spaceId, String userId, String role) {
        if (!isValidRole(role)) {
            throw new IllegalArgumentException("role 必须为 reader/writer/admin/denied");
        }
        Optional<SpaceMember> existing = memberRepo.findBySpaceIdAndUserId(spaceId, userId);
        if (existing.isPresent()) {
            existing.get().setRole(role);
            return memberRepo.save(existing.get());
        }
        return memberRepo.save(new SpaceMember(spaceId, userId, role));
    }

    public void removeMember(String spaceId, String userId) {
        memberRepo.findBySpaceIdAndUserId(spaceId, userId)
                .ifPresent(memberRepo::delete);
    }

    public List<SpaceMember> listMembers(String spaceId) {
        return memberRepo.findBySpaceId(spaceId);
    }

    private boolean isValidRole(String role) {
        return "reader".equals(role) || "writer".equals(role)
                || "admin".equals(role) || "denied".equals(role);
    }
}
