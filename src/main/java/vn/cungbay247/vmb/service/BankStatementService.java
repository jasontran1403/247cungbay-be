package vn.cungbay247.vmb.service;

import vn.cungbay247.tools.ToolsException;
import vn.cungbay247.vmb.entity.BankStatement;
import vn.cungbay247.vmb.repository.BankStatementRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;

/**
 * Quản lý sao kê ngân hàng (chỉ cho các tài khoản ngân hàng: HD, VCB).
 *
 * ── Luồng ───────────────────────────────────────────────────
 *   upload(code, file)  — lưu file .xlsx, upsert theo (code, ngày hôm nay VN).
 *   latest(code)        — bản sao kê mới nhất (hôm nay nếu có, không thì ngày
 *                         gần nhất trước đó). Dùng cho preview.
 *   statusMap()         — cho FinanceController: với mỗi tài khoản ngân hàng,
 *                         biết hôm nay đã sao kê chưa + metadata bản gần nhất.
 */
@Service
@RequiredArgsConstructor
@Log4j2
public class BankStatementService {

    /** Chỉ các tài khoản ngân hàng mới có sao kê. */
    public static final Set<String> BANK_CODES = Set.of("HD", "VCB");

    private static final ZoneId ZONE = ZoneId.of("Asia/Ho_Chi_Minh");

    /** Chỉ nhận file bảng tính (.xlsx / .xls) — FE preview bằng xlsx-js-style. */
    private static final Set<String> ALLOWED_EXT = Set.of("xlsx", "xls", "csv");

    private final BankStatementRepository repo;
    private final VmbStorageService storage;

    public static String todayVn() {
        return LocalDate.now(ZONE).toString();   // yyyy-MM-dd
    }

    private static String normCode(String code) {
        String c = code == null ? "" : code.trim().toUpperCase();
        if (!BANK_CODES.contains(c)) {
            throw new ToolsException("Tài khoản này không hỗ trợ sao kê.");
        }
        return c;
    }

    private static String extOf(String name) {
        if (name == null) return "";
        int dot = name.lastIndexOf('.');
        return dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    /**
     * Tải lên sao kê của NGÀY HÔM NAY cho tài khoản. Nếu hôm nay đã có → ghi đè
     * (xóa file cũ, cập nhật bản ghi). Trả về bản ghi đã lưu.
     */
    @Transactional
    public BankStatement upload(String code, MultipartFile file, String username) {
        return upload(code, file, username, null);
    }

    @Transactional
    public BankStatement upload(String code, MultipartFile file, String username, String detailMoment) {
        String c = normCode(code);
        if (file == null || file.isEmpty()) {
            throw new ToolsException("Chưa chọn file sao kê để tải lên.");
        }
        if (!ALLOWED_EXT.contains(extOf(file.getOriginalFilename()))) {
            throw new ToolsException("Chỉ nhận file Excel/CSV (.xlsx, .xls hoặc .csv).");
        }

        VmbStorageService.Stored stored = storage.store(file);
        String today = todayVn();
        long now = System.currentTimeMillis();

        BankStatement bs = repo.findByAccountCodeAndStatementDate(c, today).orElse(null);
        if (bs != null) {
            // Ghi đè: dọn file cũ để không rác đĩa.
            storage.delete(bs.getStoredName());
        } else {
            bs = BankStatement.builder().accountCode(c).statementDate(today).build();
        }
        bs.setStoredName(stored.storedName());
        bs.setOriginalName(stored.originalName());
        bs.setContentType(stored.contentType());
        bs.setSizeBytes(stored.size());
        bs.setUploadedAt(now);
        bs.setUploadedBy(username);
        if (detailMoment != null && !detailMoment.isBlank()) bs.setDetailMoment(detailMoment.trim());
        return repo.save(bs);
    }

    @Transactional(readOnly = true)
    public Optional<BankStatement> latest(String code) {
        return repo.findTopByAccountCodeOrderByStatementDateDescUploadedAtDesc(normCode(code));
    }

    /** Metadata dạng Map (kèm url public) cho FE. null nếu chưa có sao kê nào. */
    public Map<String, Object> toMap(BankStatement bs) {
        if (bs == null) return null;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", bs.getId());
        m.put("accountCode", bs.getAccountCode());
        m.put("statementDate", bs.getStatementDate());
        m.put("fileUrl", "/vmb-files/" + bs.getStoredName());
        m.put("originalName", bs.getOriginalName());
        m.put("contentType", bs.getContentType());
        m.put("sizeBytes", bs.getSizeBytes());
        m.put("uploadedAt", bs.getUploadedAt());
        m.put("uploadedBy", bs.getUploadedBy());
        m.put("detailMoment", bs.getDetailMoment());
        return m;
    }

    /**
     * Trạng thái sao kê theo từng mã tài khoản ngân hàng:
     *   { HD: { statementedToday, last: {..}|null }, VCB: {...} }
     */
    @Transactional(readOnly = true)
    public Map<String, Map<String, Object>> statusMap() {
        String today = todayVn();
        Map<String, Map<String, Object>> out = new LinkedHashMap<>();
        for (String c : BANK_CODES) {
            BankStatement last = repo.findTopByAccountCodeOrderByStatementDateDescUploadedAtDesc(c).orElse(null);
            boolean todayDone = last != null && today.equals(last.getStatementDate());
            Map<String, Object> st = new LinkedHashMap<>();
            st.put("statementedToday", todayDone);
            st.put("today", today);
            st.put("last", toMap(last));
            out.put(c, st);
        }
        return out;
    }
}
