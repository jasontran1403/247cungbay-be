package vn.cungbay247.vmb.service;

import vn.cungbay247.tools.ToolsException;
import vn.cungbay247.vmb.entity.PersonalLink;
import vn.cungbay247.vmb.repository.PersonalLinkRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

/**
 * Link cá nhân (tab "Link"). Mọi thao tác scope theo owner (username).
 */
@Service
@RequiredArgsConstructor
public class PersonalLinkService {

    private final PersonalLinkRepository repo;

    @Transactional(readOnly = true)
    public List<PersonalLink> list(String owner, String q) {
        String key = (q == null || q.isBlank()) ? null : q.trim();
        return repo.search(owner, key);
    }

    @Transactional
    public PersonalLink create(String owner, String name, String url, String note) {
        String nm = name == null ? "" : name.trim();
        String u  = url == null ? "" : url.trim();
        if (nm.isEmpty()) throw new ToolsException("Vui lòng nhập tên để tìm kiếm.");
        if (u.isEmpty())  throw new ToolsException("Vui lòng nhập URL.");
        u = normalizeUrl(u);
        long now = System.currentTimeMillis();
        return repo.save(PersonalLink.builder()
                .owner(owner).name(nm).url(u)
                .note(note == null ? null : note.trim())
                .createdAt(now).updatedAt(now).build());
    }

    @Transactional
    public PersonalLink update(String owner, Long id, String name, String url, String note) {
        PersonalLink l = owned(owner, id);
        if (name != null) {
            String nm = name.trim();
            if (nm.isEmpty()) throw new ToolsException("Tên không được để trống.");
            l.setName(nm);
        }
        if (url != null) {
            String u = url.trim();
            if (u.isEmpty()) throw new ToolsException("URL không được để trống.");
            l.setUrl(normalizeUrl(u));
        }
        if (note != null) l.setNote(note.trim());
        l.setUpdatedAt(System.currentTimeMillis());
        return repo.save(l);
    }

    @Transactional
    public void delete(String owner, Long id) {
        repo.delete(owned(owner, id));
    }

    private PersonalLink owned(String owner, Long id) {
        PersonalLink l = repo.findById(id).orElse(null);
        if (l == null || !Objects.equals(l.getOwner(), owner)) {
            throw new ToolsException("Không tìm thấy link.");
        }
        return l;
    }

    /** Thêm https:// nếu người dùng quên, để click mở được ngay. */
    private static String normalizeUrl(String u) {
        if (u.matches("(?i)^[a-z][a-z0-9+.\\-]*://.*")) return u;   // đã có scheme
        if (u.startsWith("//")) return "https:" + u;
        return "https://" + u;
    }

    public Map<String, Object> toMap(PersonalLink l) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", l.getId());
        m.put("name", l.getName());
        m.put("url", l.getUrl());
        m.put("note", l.getNote());
        m.put("createdAt", l.getCreatedAt());
        m.put("updatedAt", l.getUpdatedAt());
        return m;
    }
}
