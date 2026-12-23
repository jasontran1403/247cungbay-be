// src/main/java/vn/cungbay247/vmb/mail/controller/MailController.java
package vn.cungbay247.vmb.mail.controller;

import vn.cungbay247.common.response.ApiResponse;
import vn.cungbay247.tools.ToolsException;
import vn.cungbay247.common.enumtype.StatusCode;
import vn.cungbay247.vmb.mail.dto.MailDtos.*;
import vn.cungbay247.vmb.mail.service.MailSendService;
import vn.cungbay247.vmb.mail.service.MailService;
import vn.cungbay247.vmb.mail.service.MailSyncService;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Endpoint tab Mail.
 *
 *   GET    /api/tools/vmb/mail                 — danh sách (q, mode, attachOnly, unreadOnly, account, page, size)
 *   GET    /api/tools/vmb/mail/unread-count    — số thư chưa đọc
 *   GET    /api/tools/vmb/mail/{id}            — nội dung thư
 *   POST   /api/tools/vmb/mail/{id}/read       — { "read": true|false }
 *   POST   /api/tools/vmb/mail/{id}/star       — { "starred": true|false }
 *   POST   /api/tools/vmb/mail/bulk/read       — { "ids": [...], "read": true|false }
 *   POST   /api/tools/vmb/mail/bulk/star       — { "ids": [...], "starred": true|false }
 *   POST   /api/tools/vmb/mail/bulk/block      — { "ids": [...] }
 *   GET    /api/tools/vmb/mail/blocked         — danh sách địa chỉ đang chặn
 *   POST   /api/tools/vmb/mail/blocked         — { "email", "displayName" } chặn + xóa thư cũ
 *   DELETE /api/tools/vmb/mail/blocked/{id}    — bỏ chặn
 *   POST   /api/tools/vmb/mail/sync            — ép đồng bộ INBOX ngay (không chờ 1 phút)
 *   POST   /api/tools/vmb/mail/backfill?days=30 — kéo lại N ngày, ghi đè thư cũ, giữ đã đọc/sao
 *   GET    /api/tools/vmb/mail/backfill/status — tiến độ lượt vá đang chạy
 *   POST   /api/tools/vmb/mail/reset           — xóa sạch rồi kéo lại từ đầu
 *
 * WebSocket: có thư mới → đẩy {type:NEW_MAIL, added, unread} lên /topic/vmb/mail
 */
@RestController
@RequestMapping("/api/tools/vmb/mail")
@RequiredArgsConstructor
@Log4j2
public class MailController {

    private final MailService service;
    private final MailSyncService syncService;
    private final MailSendService sendService;

    @GetMapping
    public ResponseEntity<ApiResponse<Map<String, Object>>> list(
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "contains") String mode,
            @RequestParam(defaultValue = "false") boolean attachOnly,
            @RequestParam(defaultValue = "false") boolean unreadOnly,
            @RequestParam(defaultValue = "false") boolean starredOnly,
            @RequestParam(required = false) String account,
            @RequestParam(required = false) Long fromDate,
            @RequestParam(required = false) Long toDate,
            @RequestParam(required = false) Long boxId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size) {
        try {
            return ResponseEntity.ok(ApiResponse.success(
                    service.list(q, mode, attachOnly, unreadOnly, starredOnly, account,
                            fromDate, toDate, boxId, page, size), "OK"));
        } catch (Exception e) {
            log.error("[VMB-MAIL] list", e);
            return ResponseEntity.ok(ApiResponse.error(500, "Không tải được hộp thư."));
        }
    }

    /** Danh sách hộp thư + số thư của từng hộp, cho thanh chọn ở đầu trang. */
    @GetMapping("/accounts")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> accounts() {
        return ResponseEntity.ok(ApiResponse.success(service.accounts(), "OK"));
    }

    @GetMapping("/unread-count")
    public ResponseEntity<ApiResponse<Map<String, Object>>> unread() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("unread", service.unreadCount());
        return ResponseEntity.ok(ApiResponse.success(m, "OK"));
    }

    @GetMapping("/{id}")
    public ResponseEntity<ApiResponse<MailDetail>> detail(@PathVariable Long id) {
        return ResponseEntity.ok(ApiResponse.success(service.detail(id), "OK"));
    }

    @PostMapping("/{id}/read")
    public ResponseEntity<ApiResponse<Map<String, Object>>> read(@PathVariable Long id,
                                                                 @RequestBody ReadRequest body) {
        boolean read = body == null || body.getRead() == null || body.getRead();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("unread", service.markRead(id, read));
        return ResponseEntity.ok(ApiResponse.success(m, "OK"));
    }

    @PostMapping("/{id}/star")
    public ResponseEntity<ApiResponse<Map<String, Object>>> star(@PathVariable Long id,
                                                                 @RequestBody StarRequest body) {
        boolean starred = body == null || body.getStarred() == null || body.getStarred();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("starred", service.markStar(id, starred));
        return ResponseEntity.ok(ApiResponse.success(m, "OK"));
    }

    @PostMapping("/bulk/read")
    public ResponseEntity<ApiResponse<Map<String, Object>>> bulkRead(@RequestBody BulkRequest body) {
        boolean read = body != null && body.getRead() != null && body.getRead();
        return ResponseEntity.ok(ApiResponse.success(
                service.bulkRead(body == null ? null : body.getIds(), read), "OK"));
    }

    @PostMapping("/bulk/star")
    public ResponseEntity<ApiResponse<Map<String, Object>>> bulkStar(@RequestBody BulkRequest body) {
        boolean starred = body != null && body.getStarred() != null && body.getStarred();
        return ResponseEntity.ok(ApiResponse.success(
                service.bulkStar(body == null ? null : body.getIds(), starred), "OK"));
    }

    @PostMapping("/bulk/block")
    public ResponseEntity<ApiResponse<Map<String, Object>>> bulkBlock(@RequestBody BulkRequest body) {
        return ResponseEntity.ok(ApiResponse.success(
                service.bulkBlock(body == null ? null : body.getIds()), "Đã đánh dấu rác"));
    }

    // ── Gửi thư ──────────────────────────────────────────────────────

    /**
     * Gửi thư mới hoặc trả lời. Nhận multipart để đính kèm file:
     *   · phần "payload": JSON {account, to[], cc[], bcc[], subject, html, replyToId}
     *   · phần "files": 0..n tệp
     */
    @PostMapping(value = "/send", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<ApiResponse<Map<String, Object>>> send(
            @RequestPart("payload") SendRequest payload,
            @RequestPart(value = "files", required = false) List<MultipartFile> files) {
        try {
            var saved = sendService.send(
                    payload.getAccount(), payload.getTo(), payload.getCc(), payload.getBcc(),
                    payload.getSubject(), payload.getHtml(), payload.getReplyToId(), files);
            return ResponseEntity.ok(ApiResponse.success(
                    Map.of("id", saved.getId(), "threadKey",
                            saved.getThreadKey() == null ? "" : saved.getThreadKey()),
                    "Đã gửi thư"));
        } catch (ToolsException e) {
            return ResponseEntity.ok(ApiResponse.error(400, e.getMessage()));
        } catch (Exception e) {
            log.error("[VMB-MAIL] send", e);
            return ResponseEntity.ok(ApiResponse.error(500, "Gửi thư thất bại."));
        }
    }

    @GetMapping("/signature")
    public ResponseEntity<ApiResponse<Map<String, Object>>> signature(@RequestParam String account) {
        return ResponseEntity.ok(ApiResponse.success(
                Map.of("account", account, "html", sendService.signatureOf(account)), "OK"));
    }

    @PutMapping("/signature")
    public ResponseEntity<ApiResponse<Map<String, Object>>> saveSignature(@RequestBody Map<String, String> body) {
        try {
            String account = body == null ? null : body.get("account");
            sendService.saveSignature(account, body == null ? "" : body.get("html"));
            return ResponseEntity.ok(ApiResponse.success(Map.of("account", account), "Đã lưu chữ ký"));
        } catch (ToolsException e) {
            return ResponseEntity.ok(ApiResponse.error(400, e.getMessage()));
        }
    }

    // ── Hộp phân loại ────────────────────────────────────────────────

    @GetMapping("/boxes")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> boxes() {
        return ResponseEntity.ok(ApiResponse.success(service.boxes(), "OK"));
    }

    @PostMapping("/boxes")
    public ResponseEntity<ApiResponse<Map<String, Object>>> createBox(@RequestBody Map<String, String> body) {
        try {
            var box = service.createBox(body == null ? null : body.get("name"));
            return ResponseEntity.ok(ApiResponse.success(
                    Map.of("id", box.getId(), "name", box.getName()), "Đã tạo hộp " + box.getName()));
        } catch (ToolsException e) {
            return ResponseEntity.ok(ApiResponse.error(400, e.getMessage()));
        }
    }

    @PutMapping("/boxes/{id}")
    public ResponseEntity<ApiResponse<Map<String, Object>>> renameBox(@PathVariable Long id,
                                                                      @RequestBody Map<String, String> body) {
        try {
            var box = service.renameBox(id, body == null ? null : body.get("name"));
            return ResponseEntity.ok(ApiResponse.success(
                    Map.of("id", box.getId(), "name", box.getName()), "Đã đổi tên hộp"));
        } catch (ToolsException e) {
            return ResponseEntity.ok(ApiResponse.error(400, e.getMessage()));
        }
    }

    @DeleteMapping("/boxes/{id}")
    public ResponseEntity<ApiResponse<Map<String, Object>>> deleteBox(@PathVariable Long id) {
        try {
            int freed = service.deleteBox(id);
            return ResponseEntity.ok(ApiResponse.success(
                    Map.of("freed", freed), "Đã xoá hộp — " + freed + " thư được gỡ ra, không mất thư nào"));
        } catch (ToolsException e) {
            return ResponseEntity.ok(ApiResponse.error(400, e.getMessage()));
        }
    }

    /** Xếp thư vào hộp, hoặc gỡ khỏi hộp khi boxId để trống. */
    @PostMapping("/bulk/box")
    public ResponseEntity<ApiResponse<Map<String, Object>>> bulkBox(@RequestBody BulkRequest body) {
        try {
            int n = service.assignBox(body == null ? null : body.getIds(),
                    body == null ? null : body.getBoxId());
            return ResponseEntity.ok(ApiResponse.success(Map.of("updated", n),
                    body != null && body.getBoxId() != null ? "Đã xếp vào hộp" : "Đã gỡ khỏi hộp"));
        } catch (ToolsException e) {
            return ResponseEntity.ok(ApiResponse.error(400, e.getMessage()));
        }
    }

    @GetMapping("/blocked")
    public ResponseEntity<ApiResponse<List<BlockedRow>>> blocked() {
        return ResponseEntity.ok(ApiResponse.success(service.blockedList(), "OK"));
    }

    @PostMapping("/blocked")
    public ResponseEntity<ApiResponse<BlockedRow>> block(@RequestBody BlockRequest body) {
        BlockedRow row = service.block(body.getEmail(), body.getDisplayName());
        return ResponseEntity.ok(ApiResponse.success(row, "Đã đánh dấu rác"));
    }

    /** Dọn thư đã lưu của một địa chỉ — tách riêng khỏi thao tác chặn. */
    @PostMapping("/blocked/purge")
    public ResponseEntity<ApiResponse<Map<String, Object>>> purge(@RequestBody BlockRequest body) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("removed", service.purge(body.getEmail()));
        return ResponseEntity.ok(ApiResponse.success(m, "Đã xoá thư đã lưu"));
    }

    @DeleteMapping("/blocked/{id}")
    public ResponseEntity<ApiResponse<Void>> unblock(@PathVariable Long id) {
        service.unblock(id);
        return ResponseEntity.ok(ApiResponse.success(null, "Đã bỏ chặn"));
    }

    @PostMapping("/backfill")
    public ResponseEntity<ApiResponse<Map<String, Object>>> backfill(
            @RequestParam(defaultValue = "30") int days) {
        if (!syncService.isConfigured()) {
            return ResponseEntity.badRequest().body(ApiResponse.error(StatusCode.BAD_REQUEST,
                    "Chưa cấu hình app password cho hộp thư nào."));
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("regrouped", service.regroupThreads());
        m.putAll(syncService.backfill(days));
        m.put("unread", service.unreadCount());
        return ResponseEntity.ok(ApiResponse.success(m, "OK"));
    }

    @GetMapping("/backfill/status")
    public ResponseEntity<ApiResponse<Map<String, Object>>> backfillStatus() {
        return ResponseEntity.ok(ApiResponse.success(syncService.backfillStatus(), "OK"));
    }

    @PostMapping("/reset")
    public ResponseEntity<ApiResponse<Map<String, Object>>> reset() {
        if (!syncService.isConfigured()) {
            return ResponseEntity.badRequest().body(ApiResponse.error(StatusCode.BAD_REQUEST,
                    "Chưa cấu hình app password cho hộp thư nào."));
        }
        long removed = service.resetAll();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("removed", removed);
        m.put("added", syncService.syncAll());
        m.put("unread", service.unreadCount());
        return ResponseEntity.ok(ApiResponse.success(m, "OK"));
    }

    @PostMapping("/sync")
    public ResponseEntity<ApiResponse<Map<String, Object>>> sync() {
        if (!syncService.isConfigured()) {
            return ResponseEntity.badRequest().body(ApiResponse.error(StatusCode.BAD_REQUEST,
                    "Chưa cấu hình app password cho hộp thư nào nên không lấy được thư."));
        }
        long t0 = System.currentTimeMillis();
        Map<String, Object> m = new LinkedHashMap<>();
        MailSyncService.SyncResult r = syncService.sync(false);
        m.put("added", r.added());
        m.put("skipped", !r.ran());
        m.put("unread", service.unreadCount());
        log.info("[VMB-MAIL] /sync xong trong {} ms.", System.currentTimeMillis() - t0);
        return ResponseEntity.ok(ApiResponse.success(m, "OK"));
    }
}
