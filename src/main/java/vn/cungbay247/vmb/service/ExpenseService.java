package vn.cungbay247.vmb.service;

import vn.cungbay247.tools.ToolsException;
import vn.cungbay247.vmb.entity.ExpenseCategory;
import vn.cungbay247.vmb.entity.ExpenseEntry;
import vn.cungbay247.vmb.entity.ExpenseLabel;
import vn.cungbay247.vmb.repository.ExpenseCategoryRepository;
import vn.cungbay247.vmb.repository.ExpenseEntryRepository;
import vn.cungbay247.vmb.repository.ExpenseLabelRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;

/**
 * Chi tiêu cá nhân (tab "Chi tiêu"). Mọi thao tác scope theo owner (username).
 *
 * ── Khái niệm ───────────────────────────────────────────────
 *   - Danh mục (category): lần đầu seed 6 mục mặc định.
 *   - Nhãn (label): "chi cho cái gì" — chọn, không gõ tự do.
 *   - Khoản chi (entry): { labelId, categoryId, amount (VND String), spentAt }.
 *
 * Danh mục & nhãn: tạo / đổi tên được; KHÔNG xóa khi còn khoản chi dùng.
 */
@Service
@RequiredArgsConstructor
public class ExpenseService {

    private static final ZoneId ZONE = ZoneId.of("Asia/Ho_Chi_Minh");

    /** Danh mục seed lần đầu cho mỗi user. */
    private static final List<String> DEFAULT_CATEGORIES =
            List.of("Công việc", "Ăn uống", "Điện", "Nước", "Mạng", "Giải trí");

    private final ExpenseCategoryRepository catRepo;
    private final ExpenseLabelRepository labelRepo;
    private final ExpenseEntryRepository entryRepo;

    // ══════════════ DANH MỤC ══════════════

    @Transactional
    public List<ExpenseCategory> listCategories(String owner) {
        if (catRepo.countByOwner(owner) == 0) {
            long now = System.currentTimeMillis();
            for (String name : DEFAULT_CATEGORIES) {
                catRepo.save(ExpenseCategory.builder()
                        .owner(owner).name(name).createdAt(now).updatedAt(now).build());
                now++;   // giữ thứ tự seed ổn định theo createdAt
            }
        }
        return catRepo.findByOwnerOrderByCreatedAtAscIdAsc(owner);
    }

    @Transactional
    public ExpenseCategory createCategory(String owner, String name) {
        String nm = requireName(name, "danh mục");
        if (catRepo.existsByOwnerAndNameIgnoreCase(owner, nm)) {
            throw new ToolsException("Danh mục \"" + nm + "\" đã tồn tại.");
        }
        long now = System.currentTimeMillis();
        return catRepo.save(ExpenseCategory.builder()
                .owner(owner).name(nm).createdAt(now).updatedAt(now).build());
    }

    @Transactional
    public ExpenseCategory renameCategory(String owner, Long id, String name) {
        ExpenseCategory c = catRepo.findByIdAndOwner(id, owner)
                .orElseThrow(() -> new ToolsException("Không tìm thấy danh mục."));
        String nm = requireName(name, "danh mục");
        if (!c.getName().equalsIgnoreCase(nm) && catRepo.existsByOwnerAndNameIgnoreCase(owner, nm)) {
            throw new ToolsException("Danh mục \"" + nm + "\" đã tồn tại.");
        }
        c.setName(nm);
        c.setUpdatedAt(System.currentTimeMillis());
        return catRepo.save(c);
    }

    @Transactional
    public void deleteCategory(String owner, Long id) {
        ExpenseCategory c = catRepo.findByIdAndOwner(id, owner)
                .orElseThrow(() -> new ToolsException("Không tìm thấy danh mục."));
        if (entryRepo.countByCategoryId(id) > 0) {
            throw new ToolsException("Không thể xóa — vẫn còn khoản chi thuộc danh mục này.");
        }
        if (labelRepo.countByCategoryId(id) > 0) {
            throw new ToolsException("Không thể xóa — vẫn còn nhãn thuộc danh mục này.");
        }
        catRepo.delete(c);
    }

    // ══════════════ NHÃN ══════════════

    @Transactional(readOnly = true)
    public List<ExpenseLabel> listLabels(String owner) {
        return labelRepo.findByOwnerOrderByCreatedAtAscIdAsc(owner);
    }

    @Transactional
    public ExpenseLabel createLabel(String owner, String name, Long categoryId) {
        String nm = requireName(name, "nhãn");
        if (labelRepo.existsByOwnerAndNameIgnoreCase(owner, nm)) {
            throw new ToolsException("Nhãn \"" + nm + "\" đã tồn tại.");
        }
        // Mỗi nhãn BẮT BUỘC thuộc 1 danh mục (để khoản chi tự suy danh mục).
        ExpenseCategory cat = catRepo.findByIdAndOwner(categoryId == null ? -1 : categoryId, owner)
                .orElseThrow(() -> new ToolsException("Vui lòng chọn danh mục cho nhãn."));
        long now = System.currentTimeMillis();
        return labelRepo.save(ExpenseLabel.builder()
                .owner(owner).name(nm).categoryId(cat.getId())
                .createdAt(now).updatedAt(now).build());
    }

    @Transactional
    public ExpenseLabel updateLabel(String owner, Long id, String name, Long categoryId) {
        ExpenseLabel l = labelRepo.findByIdAndOwner(id, owner)
                .orElseThrow(() -> new ToolsException("Không tìm thấy nhãn."));
        if (name != null) {
            String nm = requireName(name, "nhãn");
            if (!l.getName().equalsIgnoreCase(nm) && labelRepo.existsByOwnerAndNameIgnoreCase(owner, nm)) {
                throw new ToolsException("Nhãn \"" + nm + "\" đã tồn tại.");
            }
            l.setName(nm);
        }
        if (categoryId != null) {
            ExpenseCategory cat = catRepo.findByIdAndOwner(categoryId, owner)
                    .orElseThrow(() -> new ToolsException("Danh mục không hợp lệ."));
            l.setCategoryId(cat.getId());
        }
        l.setUpdatedAt(System.currentTimeMillis());
        return labelRepo.save(l);
    }

    @Transactional
    public void deleteLabel(String owner, Long id) {
        ExpenseLabel l = labelRepo.findByIdAndOwner(id, owner)
                .orElseThrow(() -> new ToolsException("Không tìm thấy nhãn."));
        if (entryRepo.countByLabelId(id) > 0) {
            throw new ToolsException("Không thể xóa — vẫn còn khoản chi dùng nhãn này.");
        }
        labelRepo.delete(l);
    }

    // ══════════════ KHOẢN CHI ══════════════

    @Transactional(readOnly = true)
    public List<ExpenseEntry> search(String owner, Long categoryId, Long labelId, Long from, Long to, String q) {
        List<ExpenseEntry> list = entryRepo.search(owner, categoryId, labelId, from, to);
        String key = (q == null || q.isBlank()) ? null : q.trim().toLowerCase(Locale.ROOT);
        if (key == null) return list;
        // Lọc theo tên nhãn (tìm kiếm theo tên nhãn) — map labelId → name.
        Map<Long, String> labelNames = labelNameMap(owner);
        List<ExpenseEntry> out = new ArrayList<>();
        for (ExpenseEntry e : list) {
            String ln = labelNames.getOrDefault(e.getLabelId(), "");
            if (ln.toLowerCase(Locale.ROOT).contains(key)) out.add(e);
        }
        return out;
    }

    @Transactional
    public ExpenseEntry create(String owner, Long labelId, Long categoryId, String amount, Long spentAt,
                               String note, Double lat, Double lng) {
        ExpenseLabel label = labelRepo.findByIdAndOwner(labelId == null ? -1 : labelId, owner)
                .orElseThrow(() -> new ToolsException("Vui lòng chọn nhãn hợp lệ."));
        // 2026-12-20: Danh mục tự suy từ nhãn (nhãn thuộc danh mục). categoryId
        //   truyền vào chỉ là fallback cho nhãn cũ chưa gán danh mục.
        Long catId = resolveCategory(owner, label, categoryId);
        long amt = parseVnd(amount);
        if (amt <= 0) throw new ToolsException("Số tiền phải lớn hơn 0.");
        long now = System.currentTimeMillis();
        return entryRepo.save(ExpenseEntry.builder()
                .owner(owner).labelId(label.getId()).categoryId(catId)
                .amount(String.valueOf(amt))
                .spentAt(spentAt != null && spentAt > 0 ? spentAt : now)
                .note(note == null ? null : note.trim())
                .lat(lat).lng(lng)
                .createdAt(now).updatedAt(now).build());
    }

    /** Danh mục của khoản chi = danh mục của nhãn; fallback categoryId nếu nhãn chưa gán. */
    private Long resolveCategory(String owner, ExpenseLabel label, Long fallbackCategoryId) {
        if (label.getCategoryId() != null) return label.getCategoryId();
        ExpenseCategory cat = catRepo.findByIdAndOwner(fallbackCategoryId == null ? -1 : fallbackCategoryId, owner)
                .orElseThrow(() -> new ToolsException("Nhãn chưa gán danh mục — vui lòng sửa nhãn và chọn danh mục."));
        return cat.getId();
    }

    @Transactional
    public ExpenseEntry update(String owner, Long id, Long labelId, Long categoryId, String amount, Long spentAt, String note) {
        ExpenseEntry e = entryRepo.findById(id).orElse(null);
        if (e == null || !Objects.equals(e.getOwner(), owner)) {
            throw new ToolsException("Không tìm thấy khoản chi.");
        }
        if (labelId != null) {
            ExpenseLabel label = labelRepo.findByIdAndOwner(labelId, owner)
                    .orElseThrow(() -> new ToolsException("Nhãn không hợp lệ."));
            e.setLabelId(label.getId());
            // Đổi nhãn → danh mục đi theo nhãn mới.
            e.setCategoryId(resolveCategory(owner, label, categoryId));
        } else if (categoryId != null) {
            catRepo.findByIdAndOwner(categoryId, owner)
                    .orElseThrow(() -> new ToolsException("Danh mục không hợp lệ."));
            e.setCategoryId(categoryId);
        }
        if (amount != null) {
            long amt = parseVnd(amount);
            if (amt <= 0) throw new ToolsException("Số tiền phải lớn hơn 0.");
            e.setAmount(String.valueOf(amt));
        }
        if (spentAt != null && spentAt > 0) e.setSpentAt(spentAt);
        if (note != null) e.setNote(note.trim());
        e.setUpdatedAt(System.currentTimeMillis());
        return entryRepo.save(e);
    }

    @Transactional
    public void delete(String owner, Long id) {
        ExpenseEntry e = entryRepo.findById(id).orElse(null);
        if (e == null || !Objects.equals(e.getOwner(), owner)) {
            throw new ToolsException("Không tìm thấy khoản chi.");
        }
        entryRepo.delete(e);
    }

    /** Tổng chi của tháng hiện tại (giờ VN). */
    @Transactional(readOnly = true)
    public long monthlyTotal(String owner) {
        LocalDate now = LocalDate.now(ZONE);
        long from = now.withDayOfMonth(1).atStartOfDay(ZONE).toInstant().toEpochMilli();
        long to = now.withDayOfMonth(1).plusMonths(1).atStartOfDay(ZONE).toInstant().toEpochMilli() - 1;
        long sum = 0;
        for (ExpenseEntry e : entryRepo.search(owner, null, null, from, to)) sum += parseVnd(e.getAmount());
        return sum;
    }

    /** Tổng của 1 tập khoản chi (dùng cho card tổng theo filter). */
    public long sum(List<ExpenseEntry> list) {
        long s = 0;
        for (ExpenseEntry e : list) s += parseVnd(e.getAmount());
        return s;
    }

    // ── helpers ──

    private Map<Long, String> labelNameMap(String owner) {
        Map<Long, String> m = new HashMap<>();
        for (ExpenseLabel l : labelRepo.findByOwnerOrderByCreatedAtAscIdAsc(owner)) m.put(l.getId(), l.getName());
        return m;
    }

    private static String requireName(String name, String what) {
        String nm = name == null ? "" : name.trim();
        if (nm.isEmpty()) throw new ToolsException("Tên " + what + " không được để trống.");
        if (nm.length() > 120) throw new ToolsException("Tên " + what + " quá dài.");
        return nm;
    }

    /** Parse "1.500.000" / "1500000" → 1500000 (bỏ mọi ký tự không phải số). */
    private static long parseVnd(String s) {
        if (s == null) return 0;
        String digits = s.replaceAll("[^0-9]", "");
        if (digits.isEmpty()) return 0;
        try { return Long.parseLong(digits); } catch (NumberFormatException e) { return 0; }
    }

    // ── mappers ──

    public Map<String, Object> catToMap(ExpenseCategory c) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", c.getId());
        m.put("name", c.getName());
        // inUse = có khoản chi HOẶC có nhãn thuộc danh mục → chặn xóa.
        m.put("inUse", entryRepo.countByCategoryId(c.getId()) > 0 || labelRepo.countByCategoryId(c.getId()) > 0);
        return m;
    }

    public Map<String, Object> labelToMap(ExpenseLabel l) {
        return labelToMap(l, categoryNames(l.getOwner()));
    }

    public Map<String, Object> labelToMap(ExpenseLabel l, Map<Long, String> cats) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", l.getId());
        m.put("name", l.getName());
        m.put("categoryId", l.getCategoryId());
        m.put("categoryName", l.getCategoryId() == null || cats == null ? null : cats.get(l.getCategoryId()));
        m.put("inUse", entryRepo.countByLabelId(l.getId()) > 0);
        return m;
    }

    public Map<String, Object> entryToMap(ExpenseEntry e, Map<Long, String> labels, Map<Long, String> cats) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", e.getId());
        m.put("labelId", e.getLabelId());
        m.put("labelName", labels == null ? null : labels.get(e.getLabelId()));
        m.put("categoryId", e.getCategoryId());
        m.put("categoryName", cats == null ? null : cats.get(e.getCategoryId()));
        m.put("amount", e.getAmount());
        m.put("spentAt", e.getSpentAt());
        m.put("note", e.getNote());
        m.put("lat", e.getLat());
        m.put("lng", e.getLng());
        m.put("createdAt", e.getCreatedAt());
        return m;
    }

    /** map id→name cho controller build response list nhanh. */
    @Transactional(readOnly = true)
    public Map<Long, String> labelNames(String owner) { return labelNameMap(owner); }

    @Transactional(readOnly = true)
    public Map<Long, String> categoryNames(String owner) {
        Map<Long, String> m = new HashMap<>();
        for (ExpenseCategory c : catRepo.findByOwnerOrderByCreatedAtAscIdAsc(owner)) m.put(c.getId(), c.getName());
        return m;
    }
}
