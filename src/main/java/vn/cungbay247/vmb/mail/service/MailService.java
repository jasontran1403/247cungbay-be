// src/main/java/vn/cungbay247/vmb/mail/service/MailService.java
package vn.cungbay247.vmb.mail.service;

import vn.cungbay247.tools.ToolsException;
import vn.cungbay247.vmb.mail.dto.MailDtos.*;
import vn.cungbay247.vmb.mail.entity.MailAttachment;
import vn.cungbay247.vmb.mail.entity.MailBlockedSender;
import vn.cungbay247.vmb.mail.config.MailAccountsProperties;
import vn.cungbay247.vmb.mail.entity.MailBox;
import vn.cungbay247.vmb.mail.entity.MailMessage;
import vn.cungbay247.vmb.mail.repository.MailAttachmentRepository;
import vn.cungbay247.vmb.mail.repository.MailBlockedSenderRepository;
import vn.cungbay247.vmb.mail.repository.MailBoxRepository;
import vn.cungbay247.vmb.mail.repository.MailFolderStateRepository;
import vn.cungbay247.vmb.mail.repository.MailMessageRepository;
import vn.cungbay247.vmb.service.VmbStorageService;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;
import java.util.stream.Collectors;

/**
 * Truy vấn hộp thư cho UI: danh sách, nội dung, đánh dấu đọc, chặn người gửi.
 *
 * Trạng thái đã đọc chỉ nằm trong tool — không đẩy ngược lên Gmail.
 */
@Service
@RequiredArgsConstructor
@Log4j2
public class MailService {

    private final MailMessageRepository mailRepo;
    private final MailAttachmentRepository attachmentRepo;
    private final MailBlockedSenderRepository blockedRepo;
    private final MailFolderStateRepository folderStateRepo;
    private final MailBoxRepository boxRepo;
    private final VmbStorageService storage;
    private final MailAccountsProperties props;

    @Transactional(readOnly = true)
    public Map<String, Object> list(String q, String mode, boolean attachOnly, boolean unreadOnly,
                                    boolean starredOnly, String account, Long fromDate, Long toDate,
                                    Long boxId, int page, int size) {
        String needle = normalizeQuery(q, mode);
        Pageable pageable = PageRequest.of(Math.max(0, page), size <= 0 ? 50 : Math.min(size, 500));
        Page<MailMessage> paged = mailRepo.search(
                needle, attachOnly, unreadOnly, starredOnly,
                (account == null || account.isBlank()) ? null : account,
                fromDate, toDate, boxId,
                pageable);

        Map<Long, String> boxNames = boxRepo.findAll().stream()
                .collect(Collectors.toMap(MailBox::getId, MailBox::getName, (a, b) -> a));
        Map<Long, List<String>> namesByMail = attachmentNamesOf(paged.getContent());
        Map<String, Integer> threadSizes = threadSizesOf(paged.getContent());
        Map<String, Integer> unseenSizes = unseenSizesOf(paged.getContent());

        List<MailRow> rows = paged.getContent().stream().map(m -> MailRow.builder()
                .id(m.getId())
                .accountLabel(m.getAccountLabel())
                .accountEmail(m.getAccountEmail())
                .fromName(m.getFromName())
                .fromEmail(m.getFromEmail())
                .subject(m.getSubject())
                .snippet(m.getSnippet())
                .sentAt(m.getThreadLastAt() != null ? m.getThreadLastAt() : m.getSentAt())
                .seen(unseenSizes.getOrDefault(threadIdx(m.getAccountEmail(), m.getThreadKey()), 0) == 0)
                .starred(m.isStarred())
                .hasAttachment(m.isHasAttachment())
                .attachmentNames(namesByMail.getOrDefault(m.getId(), List.of()))
                .threadCount(Math.max(1,
                        threadSizes.getOrDefault(threadIdx(m.getAccountEmail(), m.getThreadKey()), 1)))
                .boxId(m.getBoxId())
                .boxName(m.getBoxId() == null ? null : boxNames.get(m.getBoxId()))
                .build()).toList();

        // Chọn một hộp thư thì các con số cũng phải của riêng hộp đó, không
        // thì badge báo số của cả hệ thống trong khi danh sách chỉ có một hộp.
        boolean one = account != null && !account.isBlank();
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("content", rows);
        res.put("totalElements", paged.getTotalElements());
        res.put("totalPages", paged.getTotalPages());
        res.put("currentPage", paged.getNumber());
        res.put("unread", one ? mailRepo.countUnreadThreadsOf(account) : mailRepo.countUnreadThreads());
        res.put("starred", one ? mailRepo.countByAccountEmailAndStarredTrue(account) : mailRepo.countByStarredTrue());
        return res;
    }

    private static String threadIdx(String accountEmail, String threadKey) {
        return accountEmail + "\u0000" + threadKey;
    }

    /** Số thư chưa đọc của từng chuỗi — dòng còn thư chưa đọc thì vẫn in đậm. */
    private Map<String, Integer> unseenSizesOf(List<MailMessage> mails) {
        List<String> keys = threadKeysOf(mails);
        if (keys.isEmpty()) return Map.of();
        Map<String, Integer> out = new LinkedHashMap<>();
        for (Object[] row : mailRepo.countUnseenByThreadKeys(keys)) {
            out.put(threadIdx((String) row[0], (String) row[1]), ((Number) row[2]).intValue());
        }
        return out;
    }

    private static List<String> threadKeysOf(List<MailMessage> mails) {
        return mails.stream()
                .map(MailMessage::getThreadKey)
                .filter(k -> k != null && !k.isBlank())
                .distinct()
                .toList();
    }

    private Map<String, Integer> threadSizesOf(List<MailMessage> mails) {
        List<String> keys = threadKeysOf(mails);
        if (keys.isEmpty()) return Map.of();
        Map<String, Integer> out = new LinkedHashMap<>();
        for (Object[] row : mailRepo.countByThreadKeys(keys)) {
            String acc = (String) row[0];
            String key = (String) row[1];
            long n = ((Number) row[2]).longValue();
            out.put(threadIdx(acc, key), (int) n);
        }
        return out;
    }

    private Map<Long, List<String>> attachmentNamesOf(List<MailMessage> mails) {
        List<Long> ids = mails.stream()
                .filter(MailMessage::isHasAttachment)
                .map(MailMessage::getId)
                .toList();
        if (ids.isEmpty()) return Map.of();
        Map<Long, List<String>> out = new LinkedHashMap<>();
        for (MailAttachment a : attachmentRepo.findByMailIdInOrderByIdAsc(ids)) {
            if (a.isInlinePart()) continue;
            out.computeIfAbsent(a.getMailId(), k -> new ArrayList<>()).add(a.getFileName());
        }
        return out;
    }

    /**
     * "chính xác"  → giữ nguyên cụm, chỉ hạ chữ thường.
     * "có chứa"    → hạ chữ thường + gộp khoảng trắng thừa.
     * Cả hai đều so bằng LIKE %…% trên tiêu đề / người gửi / trích đoạn / thân thư.
     */
    private static String normalizeQuery(String q, String mode) {
        if (q == null || q.isBlank()) return null;
        String s = q.trim().toLowerCase(Locale.ROOT);
        if (!"exact".equalsIgnoreCase(mode)) s = s.replaceAll("\\s+", " ");
        return s;
    }

    @Transactional(readOnly = true)
    public MailDetail detail(Long id) {
        MailMessage m = mailRepo.findById(id)
                .orElseThrow(() -> new ToolsException("Không tìm thấy thư."));

        List<MailMessage> chain = (m.getThreadKey() == null || m.getThreadKey().isBlank())
                ? List.of(m)
                : mailRepo.findByAccountEmailAndThreadKeyOrderBySentAtAsc(
                m.getAccountEmail(), m.getThreadKey());
        if (chain.isEmpty()) chain = List.of(m);

        Map<Long, List<AttachmentRow>> attsByMail = attachmentsOf(chain);
        List<AttachmentRow> atts = attsByMail.getOrDefault(m.getId(), List.of());

        List<ThreadItem> thread = chain.stream().map(x -> ThreadItem.builder()
                .id(x.getId())
                .fromName(x.getFromName())
                .fromEmail(x.getFromEmail())
                .toList(x.getToList())
                .ccList(x.getCcList())
                .sentAt(x.getSentAt())
                .outgoing(x.isOutgoing())
                .seen(x.isSeen())
                .bodyHtml(x.getBodyHtml())
                .bodyText(x.getBodyText())
                .attachments(attsByMail.getOrDefault(x.getId(), List.of()))
                .build()).toList();

        return MailDetail.builder()
                .thread(thread)
                .id(m.getId())
                .accountLabel(m.getAccountLabel())
                .accountEmail(m.getAccountEmail())
                .fromName(m.getFromName())
                .fromEmail(m.getFromEmail())
                .toList(m.getToList())
                .ccList(m.getCcList())
                .bccList(m.getBccList())
                .subject(m.getSubject())
                .sentAt(m.getSentAt())
                .seen(m.isSeen())
                .starred(m.isStarred())
                .bodyHtml(m.getBodyHtml())
                .bodyText(m.getBodyText())
                .encryption(m.getEncryption())
                .security(m.getSecurity())
                .authentication(m.getAuthentication())
                .boxId(m.getBoxId())
                .boxName(m.getBoxId() == null ? null
                        : boxRepo.findById(m.getBoxId()).map(MailBox::getName).orElse(null))
                .attachments(atts)
                .build();
    }

    private Map<Long, List<AttachmentRow>> attachmentsOf(List<MailMessage> mails) {
        List<Long> ids = mails.stream().map(MailMessage::getId).toList();
        if (ids.isEmpty()) return Map.of();
        Map<Long, List<AttachmentRow>> out = new LinkedHashMap<>();
        for (MailAttachment a : attachmentRepo.findByMailIdInOrderByIdAsc(ids)) {
            if (a.isInlinePart()) continue;
            out.computeIfAbsent(a.getMailId(), k -> new ArrayList<>())
                    .add(AttachmentRow.builder()
                            .id(a.getId())
                            .fileName(a.getFileName())
                            .contentType(a.getContentType())
                            .sizeBytes(a.getSizeBytes())
                            .url("/vmb-files/" + a.getStoredName())
                            .build());
        }
        return out;
    }

    /** Đánh dấu cả chuỗi hội thoại, vì ngoài danh sách mỗi chuỗi chỉ là một dòng. */
    @Transactional
    public long markRead(Long id, boolean read) {
        if (!mailRepo.existsById(id)) throw new ToolsException("Không tìm thấy thư.");
        markSeen(List.of(id), read);
        return mailRepo.countUnreadThreads();
    }

    @Transactional
    public boolean markStar(Long id, boolean starred) {
        if (!mailRepo.existsById(id)) throw new ToolsException("Không tìm thấy thư.");
        markStarred(List.of(id), starred);
        return starred;
    }

    /**
     * Thao tác hàng loạt trên danh sách id đang chọn. Một câu UPDATE cho cả
     * lô, không nạp entity nào — bấm chọn 200 thư vẫn chỉ là 1 lần ghi.
     */
    @Transactional
    public Map<String, Object> bulkRead(List<Long> ids, boolean read) {
        int n = isEmpty(ids) ? 0 : markSeen(ids, read);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("updated", n);
        m.put("unread", mailRepo.countUnreadThreads());
        return m;
    }

    @Transactional
    public Map<String, Object> bulkStar(List<Long> ids, boolean starred) {
        int n = isEmpty(ids) ? 0 : markStarred(ids, starred);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("updated", n);
        m.put("starred", mailRepo.countByStarredTrue());
        return m;
    }

    /** Đánh dấu rác theo lô: chặn mọi địa chỉ người gửi của các thư đang chọn. */
    @Transactional
    public Map<String, Object> bulkBlock(List<Long> ids) {
        Map<String, Object> res = new LinkedHashMap<>();
        if (isEmpty(ids)) {
            res.put("senders", 0);
            res.put("removed", 0);
            return res;
        }
        Map<String, String> senders = new LinkedHashMap<>();
        for (MailMessage m : mailRepo.findAllById(ids)) {
            if (m.getFromEmail() == null || m.getFromEmail().isBlank()) continue;
            senders.putIfAbsent(m.getFromEmail().toLowerCase(Locale.ROOT), m.getFromName());
        }
        for (Map.Entry<String, String> e : senders.entrySet()) {
            block(e.getKey(), e.getValue());
        }
        res.put("senders", senders.size());
        res.put("removed", 0);
        return res;
    }

    /** Đánh dấu cả chuỗi của từng id, làm hai bước để tránh lỗi MySQL 1093. */
    private int markSeen(List<Long> ids, boolean seen) {
        List<String> keys = keysOfIds(ids);
        int n = mailRepo.updateSeenByIds(ids, seen);
        if (!keys.isEmpty()) n += mailRepo.updateSeenByThreadKeys(keys, seen);
        return n;
    }

    private int markStarred(List<Long> ids, boolean starred) {
        List<String> keys = keysOfIds(ids);
        int n = mailRepo.updateStarredByIds(ids, starred);
        if (!keys.isEmpty()) n += mailRepo.updateStarredByThreadKeys(keys, starred);
        return n;
    }

    private List<String> keysOfIds(List<Long> ids) {
        return mailRepo.threadKeysOfIds(ids).stream()
                .filter(k -> k != null && !k.isBlank())
                .toList();
    }

    private static boolean isEmpty(List<Long> ids) {
        return ids == null || ids.isEmpty();
    }

    /**
     * Gán lại khóa chuỗi cho toàn bộ thư đã lưu. Duyệt từng hộp thư theo thứ
     * tự thời gian và hợp nhất hai thư khi chúng CÙNG tiêu đề, đồng thời
     * thỏa một trong hai: thư này trả lời thư kia (References / In-Reply-To),
     * hoặc hai thư nằm liền nhau. Khóa của chuỗi lấy theo id thư cũ nhất.
     * Chỉ đọc vài cột trong DB nên chạy trong một nháy, không đụng tới IMAP.
     *
     * @return số thư đổi khóa.
     */
    @Transactional
    public int regroupThreads() {
        int changed = 0;
        for (String account : mailRepo.distinctAccounts()) {
            changed += regroupAccount(mailRepo.timelineOf(account));
        }
        if (changed > 0) log.info("[VMB-MAIL] Gán lại khóa chuỗi cho {} thư.", changed);
        return changed;
    }

    private int regroupAccount(List<Object[]> timeline) {
        int n = timeline.size();
        if (n == 0) return 0;

        Long[] ids = new Long[n];
        long[] sentAt = new long[n];
        Long[] lastAt = new Long[n];
        String[] subjects = new String[n];
        String[] current = new String[n];
        Map<String, Integer> byMessageId = new HashMap<>();
        int[] parent = new int[n];

        for (int i = 0; i < n; i++) {
            Object[] row = timeline.get(i);
            ids[i] = ((Number) row[0]).longValue();
            subjects[i] = MailThreadKey.normalize((String) row[1]);
            current[i] = (String) row[2];
            String messageId = (String) row[3];
            if (messageId != null) byMessageId.putIfAbsent(messageId, i);
            sentAt[i] = row[5] == null ? 0L : ((Number) row[5]).longValue();
            lastAt[i] = row[6] == null ? null : ((Number) row[6]).longValue();
            parent[i] = i;
        }

        for (int i = 0; i < n; i++) {
            for (String ref : MailThreadKey.parseRefs((String) timeline.get(i)[4])) {
                Integer j = byMessageId.get(ref);
                if (j != null && !j.equals(i) && subjects[i].equals(subjects[j])) union(parent, i, j);
            }
        }
        for (int i = 1; i < n; i++) {
            if (subjects[i].equals(subjects[i - 1])) union(parent, i, i - 1);
        }

        // Timeline đã sắp xếp theo thời gian nên phần tử đầu tiên gặp của mỗi
        // nhóm chính là thư cũ nhất — lấy id đó làm khóa, và thư cuối cùng gặp
        // cho mốc "lần trao đổi gần nhất" của cả chuỗi.
        Map<Integer, String> keyOfRoot = new HashMap<>();
        Map<Integer, Long> newestOfRoot = new HashMap<>();
        int changed = 0;
        for (int i = 0; i < n; i++) {
            int root = find(parent, i);
            String key = keyOfRoot.get(root);
            if (key == null) {
                key = MailThreadKey.run(ids[i]);
                keyOfRoot.put(root, key);
            }
            if (!key.equals(current[i])) {
                mailRepo.setThreadKey(ids[i], key);
                changed++;
            }
            Long seen = newestOfRoot.get(root);
            if (seen == null || sentAt[i] > seen) newestOfRoot.put(root, sentAt[i]);
        }

        // Gom các thư cùng mốc rồi cập nhật một lượt, tránh mỗi thư một câu UPDATE.
        Map<Long, List<Long>> idsByLast = new LinkedHashMap<>();
        for (int i = 0; i < n; i++) {
            Long want = newestOfRoot.get(find(parent, i));
            if (want == null || want.equals(lastAt[i])) continue;
            idsByLast.computeIfAbsent(want, k -> new ArrayList<>()).add(ids[i]);
        }
        for (Map.Entry<Long, List<Long>> e : idsByLast.entrySet()) {
            mailRepo.setThreadLastAt(e.getValue(), e.getKey());
        }
        return changed;
    }

    private static int find(int[] parent, int i) {
        while (parent[i] != i) {
            parent[i] = parent[parent[i]];
            i = parent[i];
        }
        return i;
    }

    private static void union(int[] parent, int a, int b) {
        int ra = find(parent, a);
        int rb = find(parent, b);
        if (ra == rb) return;
        if (ra < rb) parent[rb] = ra; else parent[ra] = rb;
    }

    /**
     * Danh sách hộp thư cho thanh chọn: lấy từ cấu hình (kể cả hộp chưa có
     * thư nào) rồi ghép số liệu đang có trong DB. Hộp đã bị gỡ khỏi cấu hình
     * nhưng còn thư cũ vẫn được liệt kê để không giấu mất dữ liệu.
     */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> accounts() {
        Map<String, Long> unread = new LinkedHashMap<>();
        for (Object[] row : mailRepo.unreadThreadsByAccount()) {
            unread.put((String) row[0], ((Number) row[1]).longValue());
        }
        Map<String, long[]> stats = new LinkedHashMap<>();
        for (Object[] row : mailRepo.statsByAccount()) {
            String email = (String) row[0];
            stats.put(email, new long[] {
                    ((Number) row[1]).longValue(),
                    unread.getOrDefault(email, 0L),
            });
        }

        List<Map<String, Object>> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (MailAccountsProperties.Account acc : props.getAccounts()) {
            String email = acc.getEmail();
            if (email == null || email.isBlank()) continue;
            seen.add(email);
            out.add(accountRow(email, acc.getLabel(), stats.get(email), acc.usable()));
        }
        for (Map.Entry<String, long[]> e : stats.entrySet()) {
            if (seen.contains(e.getKey())) continue;
            out.add(accountRow(e.getKey(), null, e.getValue(), false));
        }
        return out;
    }

    private static Map<String, Object> accountRow(String email, String label, long[] stat, boolean usable) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("email", email);
        m.put("label", label != null && !label.isBlank() ? label : email);
        m.put("total", stat == null ? 0L : stat[0]);
        m.put("unread", stat == null ? 0L : stat[1]);
        m.put("usable", usable);
        return m;
    }

    @Transactional(readOnly = true)
    public long unreadCount() {
        return mailRepo.countUnreadThreads();
    }

    // ── Chặn người gửi ────────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<BlockedRow> blockedList() {
        List<BlockedRow> rows = blockedRepo.findAllByOrderByBlockedAtDesc().stream()
                .map(MailService::toBlockedRow)
                .toList();
        // Kèm số thư CÒN lưu của từng địa chỉ để biết có gì để dọn hay không.
        for (BlockedRow r : rows) {
            r.setStoredCount(mailRepo.countByFromEmailIgnoreCase(r.getEmail()));
        }
        return rows;
    }

    /**
     * Đánh dấu rác: thêm địa chỉ vào danh sách chặn. Danh sách này dùng chung
     * cho MỌI hộp thư — bất kỳ hộp nào kéo về mà gặp địa chỉ trong danh sách
     * là bỏ qua, không ghi vào DB.
     *
     * 2026-12-02: KHÔNG xoá thư đã lưu nữa. Chặn là chuyện của thư sắp tới;
     * thư cũ còn nguyên để tra cứu, muốn dọn thì bấm xoá riêng ({@link #purge}).
     */
    @Transactional
    public BlockedRow block(String email, String displayName) {
        if (email == null || email.isBlank()) throw new ToolsException("Thiếu địa chỉ cần chặn.");
        String key = email.trim().toLowerCase(Locale.ROOT);

        MailBlockedSender entity = blockedRepo.findByEmailIgnoreCase(key)
                .orElseGet(() -> MailBlockedSender.builder().email(key).build());
        entity.setDisplayName(displayName);
        entity.setBlockedAt(System.currentTimeMillis());
        if (entity.getRemovedCount() == null) entity.setRemovedCount(0);
        MailBlockedSender saved = blockedRepo.save(entity);

        long kept = mailRepo.countByFromEmailIgnoreCase(key);
        log.info("[VMB-MAIL] Chặn {} — giữ nguyên {} thư đã lưu, không nhận thư mới từ địa chỉ này.",
                key, kept);
        return toBlockedRow(saved);
    }

    /** Xoá hẳn các thư đã lưu của một địa chỉ (kèm file đính kèm trên đĩa). */
    @Transactional
    public long purge(String email) {
        if (email == null || email.isBlank()) throw new ToolsException("Thiếu địa chỉ cần xoá thư.");
        String key = email.trim().toLowerCase(Locale.ROOT);

        List<MailMessage> owned = mailRepo.findByFromEmailIgnoreCase(key);
        if (owned.isEmpty()) return 0;

        List<Long> ids = owned.stream().map(MailMessage::getId).toList();
        for (MailAttachment a : attachmentRepo.findByMailIdIn(ids)) storage.delete(a.getStoredName());
        attachmentRepo.deleteByMailIdIn(ids);
        mailRepo.deleteAll(owned);

        blockedRepo.findByEmailIgnoreCase(key).ifPresent(b -> {
            b.setRemovedCount((b.getRemovedCount() == null ? 0 : b.getRemovedCount()) + owned.size());
            blockedRepo.save(b);
        });

        log.info("[VMB-MAIL] Xoá {} thư đã lưu của {}.", owned.size(), key);
        return owned.size();
    }

    private static BlockedRow toBlockedRow(MailBlockedSender b) {
        return BlockedRow.builder()
                .id(b.getId()).email(b.getEmail()).displayName(b.getDisplayName())
                .blockedAt(b.getBlockedAt()).removedCount(b.getRemovedCount())
                .build();
    }

    /** Bỏ chặn — thư MỚI của địa chỉ này sẽ được lưu lại từ lần fetch sau. */
    @Transactional
    public void unblock(Long id) {
        blockedRepo.deleteById(id);
    }

    @Transactional
    public long resetAll() {
        for (MailAttachment a : attachmentRepo.findAll()) {
            storage.delete(a.getStoredName());
        }
        attachmentRepo.deleteAllInBatch();
        long n = mailRepo.count();
        mailRepo.deleteAllInBatch();
        folderStateRepo.deleteAllInBatch();
        log.info("[VMB-MAIL] Xóa sạch {} thư đã lưu — vòng đồng bộ kế tiếp sẽ kéo lại từ đầu.", n);
        return n;
    }

    // ── Hộp phân loại ────────────────────────────────────────────────

    /** Danh sách hộp kèm số chuỗi thư đang nằm trong từng hộp. */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> boxes() {
        Map<Long, Long> counts = new HashMap<>();
        for (Object[] r : mailRepo.countThreadsByBox()) {
            if (r[0] != null) counts.put(((Number) r[0]).longValue(), ((Number) r[1]).longValue());
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (MailBox b : boxRepo.findAllByOrderByNameAsc()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", b.getId());
            m.put("name", b.getName());
            m.put("count", counts.getOrDefault(b.getId(), 0L));
            out.add(m);
        }
        return out;
    }

    @Transactional
    public MailBox createBox(String name) {
        String clean = cleanBoxName(name);
        boxRepo.findByNameIgnoreCase(clean).ifPresent(b -> {
            throw new ToolsException("Đã có hộp tên này.");
        });
        return boxRepo.save(MailBox.builder()
                .name(clean)
                .createdAt(System.currentTimeMillis())
                .build());
    }

    @Transactional
    public MailBox renameBox(Long id, String name) {
        String clean = cleanBoxName(name);
        MailBox box = boxRepo.findById(id).orElseThrow(() -> new ToolsException("Không thấy hộp này."));
        boxRepo.findByNameIgnoreCase(clean).ifPresent(other -> {
            if (!other.getId().equals(id)) throw new ToolsException("Đã có hộp tên này.");
        });
        box.setName(clean);
        return boxRepo.save(box);
    }

    /** Xoá hộp: thư bên trong chỉ bị gỡ ra, không mất. */
    @Transactional
    public int deleteBox(Long id) {
        if (!boxRepo.existsById(id)) throw new ToolsException("Không thấy hộp này.");
        int freed = mailRepo.clearBox(id);
        boxRepo.deleteById(id);
        return freed;
    }

    /**
     * Xếp các thư đã chọn vào hộp, hoặc gỡ khỏi hộp khi {@code boxId} null.
     * Thao tác theo CHUỖI: danh sách hiển thị mỗi chuỗi một dòng, nên xếp lẻ
     * từng thư sẽ ra cảnh nửa chuỗi nằm trong hộp nửa nằm ngoài.
     */
    @Transactional
    public int assignBox(List<Long> ids, Long boxId) {
        if (ids == null || ids.isEmpty()) return 0;
        if (boxId != null && !boxRepo.existsById(boxId)) throw new ToolsException("Không thấy hộp này.");
        List<String> keys = mailRepo.threadKeysOfIds(ids);
        if (keys.isEmpty()) return 0;
        return mailRepo.setBoxByThreadKeys(keys, boxId);
    }

    private String cleanBoxName(String name) {
        String clean = name == null ? "" : name.trim().replaceAll("\\s+", " ");
        if (clean.isEmpty()) throw new ToolsException("Nhập tên hộp.");
        if (clean.length() > 120) throw new ToolsException("Tên hộp tối đa 120 ký tự.");
        return clean;
    }

}
