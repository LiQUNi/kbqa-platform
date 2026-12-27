package com.kbqa.kb;

import com.kbqa.kb.entity.Document;
import com.kbqa.kb.entity.KnowledgeSpace;
import com.kbqa.kb.entity.SpaceMember;
import com.kbqa.kb.repository.DocumentRepository;
import com.kbqa.kb.repository.KnowledgeSpaceRepository;
import com.kbqa.kb.repository.SpaceMemberRepository;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Comparator;
import java.util.List;

/**
 * 缓存上下文指纹（D-06 冻结）：知识版本 + 权限 + 空间可见性。
 *
 * <p>它不是授权判断本身（授权仍在入口与返回前由 {@code PermissionService} 判定），
 * 只是把“同一条缓存只能被同一知识版本、同一权限上下文的请求复用”这件事编码成等值匹配的字符串。
 * 任何一项变化都会得到不同指纹，旧条目自然 miss。
 */
@Service
public class KnowledgeScopeService {

    private final KnowledgeSpaceRepository spaceRepo;
    private final SpaceMemberRepository memberRepo;
    private final DocumentRepository docRepo;

    public KnowledgeScopeService(KnowledgeSpaceRepository spaceRepo,
                                 SpaceMemberRepository memberRepo,
                                 DocumentRepository docRepo) {
        this.spaceRepo = spaceRepo;
        this.memberRepo = memberRepo;
        this.docRepo = docRepo;
    }

    /** @return 指纹；空间不存在时返回 null（调用方按“没有可信上下文”走 miss，不写缓存） */
    public String scopeFor(String spaceId, String userId) {
        if (spaceId == null) return null;
        KnowledgeSpace space = spaceRepo.findById(spaceId).orElse(null);
        if (space == null) return null;
        String role = memberRepo.findBySpaceIdAndUserId(spaceId, userId)
                .map(SpaceMember::getRole).orElse("none");
        String permScope = String.valueOf(space.getVisibility()) + '|' + role;

        StringBuilder knowledge = new StringBuilder();
        List<Document> documents = docRepo.findBySpaceId(spaceId).stream()
                .sorted(Comparator.comparing(Document::getId)).toList();
        for (Document document : documents) {
            if (document.getActiveVersionId() == null) continue;
            knowledge.append(document.getId()).append(':')
                    .append(document.getActiveVersionId()).append(':')
                    .append(document.getActiveGeneration()).append(';');
        }
        return sha256Hex(spaceId + '|' + permScope + '|' + knowledge);
    }

    static String sha256Hex(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : hash) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }
}
