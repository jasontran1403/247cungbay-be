package vn.cungbay247.vmb.controller;

import vn.cungbay247.common.response.ApiResponse;
import vn.cungbay247.tools.ToolsException;
import vn.cungbay247.vmb.dto.VmbInvoiceDraft;
import vn.cungbay247.vmb.service.VmbInvoiceDraftService;
import vn.cungbay247.vmb.service.VmbInvoiceQueryService;
import vn.cungbay247.vmb.service.VmbPendingInvoiceService;
import vn.cungbay247.vmb.service.VmbVinvoiceService;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * ── 2026-11-20 (v3) ──────────────────────────────────────
 * Endpoint trang "Quản lý hóa đơn" (list theo group) + bản thể hiện nháp.
 *
 *   GET /api/tools/vmb/invoices?page&size&q&fromDate&toDate
 *       → danh sách đơn vị hóa đơn (group / booking), mới nhất trước.
 *   GET /api/tools/vmb/invoices/draft?bookingId&kind=GROUP|BOOKING
 *       → bản thể hiện hóa đơn NHÁP (xem tạm, PDF, dựng từ vé của đơn vị đó).
 *   GET /api/tools/vmb/invoices/detail?bookingId&kind=GROUP|BOOKING
 *       → JSON cấu trúc của {@link VmbInvoiceDraft} (items, seller, buyer, totals)
 *         cho FE render block chi tiết khi expand row ở trang Quản lý hóa đơn.
 */
@RestController
@RequestMapping("/api/tools/vmb")
@RequiredArgsConstructor
@Log4j2
public class VmbInvoiceController {

    private final VmbInvoiceQueryService service;
    private final VmbInvoiceDraftService draftService;
    private final VmbVinvoiceService vinvoiceService;
    private final VmbPendingInvoiceService pendingService;

    @GetMapping("/invoices")
    public ResponseEntity<ApiResponse<Map<String, Object>>> list(
            @RequestParam(defaultValue = "0")  int page,
            @RequestParam(defaultValue = "50") int size,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) Long companyId,
            @RequestParam(required = false) String passengers,
            @RequestParam(required = false) Long fromDate,
            @RequestParam(required = false) Long toDate) {
        try {
            return ResponseEntity.ok(ApiResponse.success(
                    service.search(q, companyId, passengers, fromDate, toDate, page, size), "OK"));
        } catch (Exception e) {
            log.error("[VMB] list invoices", e);
            return ResponseEntity.ok(ApiResponse.error(500, "Không tải được danh sách hóa đơn."));
        }
    }

    /**
     * Hóa đơn nháp (PDF) của 1 đơn vị hóa đơn.
     *   - VinVoice đã cấu hình → gọi createInvoiceDraft, trả PDF thật:
     *       { mode: "PDF", pdfBase64 }
     *   - Chưa cấu hình / VinVoice lỗi → { mode: "ERROR", error }
     */
    @GetMapping("/invoices/draft")
    public ResponseEntity<ApiResponse<Map<String, Object>>> draft(
            @RequestParam Long bookingId,
            @RequestParam(defaultValue = "BOOKING") String kind,
            @RequestParam(required = false) Long anchorTicketId) {
        try {
            VmbInvoiceDraft draft = draftService.build(kind, bookingId, anchorTicketId);
            Map<String, Object> out = new LinkedHashMap<>();
            if (!vinvoiceService.isConfigured()) {
                out.put("mode", "ERROR");
                out.put("error", "Chưa cấu hình tài khoản VinVoice Viettel.");
            } else {
                try {
                    out.put("mode", "PDF");
                    out.put("pdfBase64", vinvoiceService.createDraftPdfBase64(draft));
                } catch (ToolsException ve) {
                    out.put("mode", "ERROR");
                    out.put("error", ve.getMessage());
                }
            }
            // Tên file khi user tải PDF:
            //   - Hóa đơn TÁCH theo vé (anchorTicketId != null):
            //       "Draft-Invoice-<tên khách>-<số vé | mã booking>.pdf"
            //   - Hóa đơn chung cả booking/group: "Draft-Invoice-<id1>-<id2>-...pdf"
            // (xem VmbInvoiceDraftService.downloadFileName)
            out.put("fileName", VmbInvoiceDraftService.downloadFileName(draft, anchorTicketId != null));
            return ResponseEntity.ok(ApiResponse.success(out, "OK"));
        } catch (ToolsException e) {
            return ResponseEntity.ok(ApiResponse.error(400, e.getMessage()));
        } catch (Exception e) {
            log.error("[VMB] invoice draft booking={} kind={}", bookingId, kind, e);
            return ResponseEntity.ok(ApiResponse.error(500, "Không dựng được hóa đơn nháp."));
        }
    }

    /**
     * Đẩy hóa đơn lên tab "Hóa đơn chưa phát hành" trên vinvoice.viettel.vn.
     * KHÔNG cần USB token — Viettel lưu dưới dạng nháp (có reservationCode),
     * kế toán có thể ký + phát hành thủ công hoặc xóa trên web vinvoice.
     *
     *   POST /api/tools/vmb/invoices/create-pending?bookingId=...&kind=GROUP|BOOKING
     */
    @PostMapping("/invoices/create-pending")
    public ResponseEntity<ApiResponse<Map<String, Object>>> createPending(
            @RequestParam Long bookingId,
            @RequestParam(defaultValue = "BOOKING") String kind,
            @RequestParam(required = false) Long anchorTicketId) {
        try {
            Map<String, Object> out = pendingService.push(bookingId, kind, anchorTicketId);
            return ResponseEntity.ok(ApiResponse.success(out,
                    "Đã đẩy hóa đơn lên tab \"Hóa đơn chưa phát hành\" trên vinvoice."));
        } catch (ToolsException e) {
            return ResponseEntity.ok(ApiResponse.error(400, e.getMessage()));
        } catch (Exception e) {
            log.error("[VMB] create-pending booking={} kind={}", bookingId, kind, e);
            return ResponseEntity.ok(ApiResponse.error(500,
                    "Không đẩy được hóa đơn: " + e.getMessage()));
        }
    }

    @PostMapping("/invoices/check-pending")
    public ResponseEntity<ApiResponse<Map<String, Object>>> checkPending(
            @RequestParam Long bookingId,
            @RequestParam(defaultValue = "BOOKING") String kind,
            @RequestParam(required = false) Long anchorTicketId) {
        try {
            Map<String, Object> out = pendingService.check(bookingId, kind, anchorTicketId);
            return ResponseEntity.ok(ApiResponse.success(out, "OK"));
        } catch (ToolsException e) {
            return ResponseEntity.ok(ApiResponse.error(400, e.getMessage()));
        } catch (Exception e) {
            log.error("[VMB] check-pending booking={} kind={}", bookingId, kind, e);
            return ResponseEntity.ok(ApiResponse.error(500,
                    "Không kiểm tra được hóa đơn: " + e.getMessage()));
        }
    }

    /**
     * ── 2026-11-20 ── Chi tiết hóa đơn dạng JSON cho FE expand row.
     * Không gọi VinVoice (không tạo PDF), chỉ dumps cấu trúc items/thuế/tổng.
     */
    @GetMapping("/invoices/detail")
    public ResponseEntity<ApiResponse<VmbInvoiceDraft>> detail(
            @RequestParam Long bookingId,
            @RequestParam(defaultValue = "BOOKING") String kind,
            @RequestParam(required = false) Long anchorTicketId) {
        try {
            VmbInvoiceDraft draft = draftService.build(kind, bookingId, anchorTicketId);
            return ResponseEntity.ok(ApiResponse.success(draft, "OK"));
        } catch (ToolsException e) {
            return ResponseEntity.ok(ApiResponse.error(400, e.getMessage()));
        } catch (Exception e) {
            log.error("[VMB] invoice detail booking={} kind={}", bookingId, kind, e);
            return ResponseEntity.ok(ApiResponse.error(500, "Không dựng được chi tiết hóa đơn."));
        }
    }

}