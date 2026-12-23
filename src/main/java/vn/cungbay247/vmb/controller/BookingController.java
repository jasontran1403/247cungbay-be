package vn.cungbay247.vmb.controller;

import vn.cungbay247.common.response.ApiResponse;
import vn.cungbay247.common.enumtype.StatusCode;
import vn.cungbay247.tools.ToolsException;
import vn.cungbay247.vmb.dto.VmbDtos.*;
import vn.cungbay247.vmb.enumtype.VmbFeeType;
import vn.cungbay247.vmb.service.BookingProofService;
import vn.cungbay247.vmb.service.BookingService;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Endpoint cho tab Vé máy bay.
 *
 * ── Endpoints mới (2026-09-19) ──────────────────────────────
 *   GET    /api/tools/vmb/fee-types              — dropdown loại phí VN
 *
 *   POST   /api/tools/vmb/bookings/{id}/proofs   — upload 1 file bằng chứng
 *                                                   (query param ?ticketId=X
 *                                                   để gắn ticket; bỏ qua để
 *                                                   gắn booking-level)
 *   DELETE /api/tools/vmb/proofs/{proofId}       — xóa 1 file bằng chứng
 *
 * ── Endpoint hóa đơn cập nhật ─────────────────────────────
 *   POST/PUT /invoices     — thay {@code ticketId} single bằng {@code ticketIds}
 *                             (repeated param). Empty = chung cả booking.
 */
@RestController
@RequestMapping("/api/tools/vmb")
@RequiredArgsConstructor
@Log4j2
public class BookingController {

    private final BookingService service;
    private final BookingProofService proofService;

    // ── FEE TYPES (dropdown) ───────────────────────────────────

    @GetMapping("/fee-types")
    public ResponseEntity<ApiResponse<List<FeeTypeIO>>> feeTypes() {
        List<FeeTypeIO> list = VmbFeeType.LABELS_VI.entrySet().stream()
                .map(e -> FeeTypeIO.builder().code(e.getKey()).label(e.getValue()).build())
                .toList();
        return ResponseEntity.ok(ApiResponse.success(list, "OK"));
    }

    // ── BOOKINGS ───────────────────────────────────────────────

    @GetMapping("/bookings")
    public ResponseEntity<ApiResponse<Map<String, Object>>> list(
            @RequestParam(defaultValue = "0")  int page,
            @RequestParam(defaultValue = "50") int size,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) Long fromSale,
            @RequestParam(required = false) Long toSale,
            @RequestParam(required = false) String paymentStatus,
            // 2026-11-17: compact=true cho tab Customers — payload gọn, map nhanh.
            @RequestParam(defaultValue = "false") boolean compact) {
        try {
            var paged = service.list(q, fromSale, toSale, paymentStatus, page, size, compact);
            java.util.List<vn.cungbay247.vmb.dto.VmbDtos.BookingIO> content;
            if (compact) {
                // Chế độ gọn: bỏ linkedBookings, mặt vé, file…
                var bookingIds = paged.getContent().stream()
                        .map(vn.cungbay247.vmb.entity.Booking::getId)
                        .toList();
                var crossMap = service.findCrossInvoicesBatchCompact(bookingIds);
                content = paged.getContent().stream()
                        .map(b -> VmbMapper.toBookingIOCompact(
                                b, crossMap.getOrDefault(b.getId(), java.util.List.of())))
                        .toList();
            } else {
                // 2026-11-17: Batch cross-invoice 1 query cho cả trang (tránh N+1
                //   findCrossByBookingId gọi từng booking → chậm khi size lớn).
                var bookingIds = paged.getContent().stream()
                        .map(vn.cungbay247.vmb.entity.Booking::getId)
                        .toList();
                var crossMap = service.findCrossInvoicesBatch(bookingIds);
                content = paged.getContent().stream()
                        .map(b -> {
                            var linked = service.findLinkedBookings(b);
                            var cross  = crossMap.getOrDefault(b.getId(), java.util.List.of());
                            return VmbMapper.toBookingIO(b, linked, service.ownerCodeOf(b, linked), cross);
                        })
                        .toList();
            }
            service.enrichCompanies(content);
            Map<String, Object> res = new LinkedHashMap<>();
            res.put("content",       content);
            res.put("totalElements", paged.getTotalElements());
            res.put("totalPages",    paged.getTotalPages());
            res.put("currentPage",   paged.getNumber());
            return ResponseEntity.ok(ApiResponse.success(res, "OK"));
        } catch (Exception e) {
            log.error("[VMB] list bookings", e);
            return ResponseEntity.ok(ApiResponse.error(500, "Không tải được danh sách vé."));
        }
    }

    @GetMapping("/bookings/totals")
    public ResponseEntity<ApiResponse<List<BookingTotals>>> totals(
            @RequestParam(required = false) String q,
            @RequestParam(required = false) Long fromSale,
            @RequestParam(required = false) Long toSale,
            @RequestParam(required = false) String paymentStatus) {
        try {
            return ResponseEntity.ok(ApiResponse.success(service.totals(q, fromSale, toSale, paymentStatus), "OK"));
        } catch (Exception e) {
            log.error("[VMB] totals", e);
            return ResponseEntity.ok(ApiResponse.error(500, "Không tính được tổng."));
        }
    }

    @GetMapping("/bookings/{id}")
    public ResponseEntity<ApiResponse<BookingIO>> get(@PathVariable Long id) {
        try {
            var full = service.findFull(id);
            var linked = service.findLinkedBookings(full);
            var cross  = service.findCrossInvoices(full);
            var b = VmbMapper.toBookingIO(full, linked, service.ownerCodeOf(full, linked), cross);
            service.enrichCompanies(List.of(b));
            return ResponseEntity.ok(ApiResponse.success(b, "OK"));
        } catch (ToolsException e) {
            return ResponseEntity.ok(ApiResponse.error(404, e.getMessage()));
        } catch (Exception e) {
            log.error("[VMB] get booking {}", id, e);
            return ResponseEntity.ok(ApiResponse.error(500, "Lỗi máy chủ."));
        }
    }

    @PostMapping("/bookings")
    public ResponseEntity<ApiResponse<BookingIO>> create(@RequestBody SaveBookingRequest req) {
        try {
            var saved = service.create(req);
            var linked = service.findLinkedBookings(saved);
            var cross  = service.findCrossInvoices(saved);
            return ResponseEntity.ok(ApiResponse.success(
                    VmbMapper.toBookingIO(saved, linked, service.ownerCodeOf(saved, linked), cross), "Đã tạo booking"));
        } catch (ToolsException e) {
            return ResponseEntity.ok(ApiResponse.error(400, e.getMessage()));
        } catch (Exception e) {
            log.error("[VMB] create booking", e);
            return ResponseEntity.ok(ApiResponse.error(500, "Tạo booking thất bại."));
        }
    }

    @PutMapping("/bookings/{id}")
    public ResponseEntity<ApiResponse<BookingIO>> update(@PathVariable Long id, @RequestBody SaveBookingRequest req) {
        try {
            var saved = service.update(id, req);
            var linked = service.findLinkedBookings(saved);
            var cross  = service.findCrossInvoices(saved);
            return ResponseEntity.ok(ApiResponse.success(
                    VmbMapper.toBookingIO(saved, linked, service.ownerCodeOf(saved, linked), cross), "Đã cập nhật"));
        } catch (ToolsException e) {
            return ResponseEntity.ok(ApiResponse.error(400, e.getMessage()));
        } catch (Exception e) {
            log.error("[VMB] update booking {}", id, e);
            return ResponseEntity.ok(ApiResponse.error(500, "Cập nhật thất bại."));
        }
    }

    @DeleteMapping("/bookings/{id}")
    public ResponseEntity<ApiResponse<Void>> delete(@PathVariable Long id) {
        try {
            service.delete(id);
            return ResponseEntity.ok(ApiResponse.success(null, "Đã xóa"));
        } catch (Exception e) {
            log.error("[VMB] delete booking {}", id, e);
            return ResponseEntity.ok(ApiResponse.error(500, "Xóa thất bại."));
        }
    }

    // ── MẶT VÉ (booking-level face) ──────────────────────────

    @PostMapping(value = "/bookings/{id}/face", consumes = "multipart/form-data")
    public ResponseEntity<ApiResponse<TicketFileIO>> uploadBookingFace(
            @PathVariable Long id, @RequestParam("file") MultipartFile file) {
        try {
            return ResponseEntity.ok(ApiResponse.success(
                    VmbMapper.toTicketFileIO(service.uploadBookingFace(id, file)),
                    "Đã tải mặt vé chung"));
        } catch (ToolsException e) {
            return ResponseEntity.ok(ApiResponse.error(400, e.getMessage()));
        } catch (Exception e) {
            log.error("[VMB] upload booking face {}", id, e);
            return ResponseEntity.ok(ApiResponse.error(500, "Tải file thất bại."));
        }
    }

    @DeleteMapping("/bookings/{id}/face")
    public ResponseEntity<ApiResponse<Void>> deleteBookingFace(@PathVariable Long id) {
        try {
            service.deleteBookingFace(id);
            return ResponseEntity.ok(ApiResponse.success(null, "Đã xóa"));
        } catch (ToolsException e) {
            return ResponseEntity.ok(ApiResponse.error(400, e.getMessage()));
        } catch (Exception e) {
            log.error("[VMB] delete booking face {}", id, e);
            return ResponseEntity.ok(ApiResponse.error(500, "Xóa thất bại."));
        }
    }

    /** Xoá một file mặt vé cụ thể (một scope có thể có nhiều file). */
    @DeleteMapping("/bookings/faces/{fileId}")
    public ResponseEntity<ApiResponse<Void>> deleteFaceFile(@PathVariable Long fileId) {
        try {
            service.deleteFaceFile(fileId);
            return ResponseEntity.ok(ApiResponse.success(null, "Đã xoá file mặt vé."));
        } catch (ToolsException e) {
            return ResponseEntity.badRequest().body(ApiResponse.error(StatusCode.BAD_REQUEST, e.getMessage()));
        } catch (Exception e) {
            log.error("[VMB] delete face file {}", fileId, e);
            return ResponseEntity.internalServerError().body(ApiResponse.error(StatusCode.INTERNAL_SERVER_ERROR, "Lỗi hệ thống."));
        }
    }

    // ── MẶT VÉ (ticket-level face) ───────────────────────────

    @PostMapping(value = "/tickets/{id}/face", consumes = "multipart/form-data")
    public ResponseEntity<ApiResponse<TicketFileIO>> uploadTicketFace(
            @PathVariable Long id, @RequestParam("file") MultipartFile file) {
        try {
            return ResponseEntity.ok(ApiResponse.success(
                    VmbMapper.toTicketFileIO(service.uploadTicketFace(id, file)),
                    "Đã tải mặt vé"));
        } catch (ToolsException e) {
            return ResponseEntity.ok(ApiResponse.error(400, e.getMessage()));
        } catch (Exception e) {
            log.error("[VMB] upload ticket face {}", id, e);
            return ResponseEntity.ok(ApiResponse.error(500, "Tải file thất bại."));
        }
    }

    @DeleteMapping("/tickets/{id}/face")
    public ResponseEntity<ApiResponse<Void>> deleteTicketFace(@PathVariable Long id) {
        try {
            service.deleteTicketFace(id);
            return ResponseEntity.ok(ApiResponse.success(null, "Đã xóa"));
        } catch (ToolsException e) {
            return ResponseEntity.ok(ApiResponse.error(400, e.getMessage()));
        } catch (Exception e) {
            log.error("[VMB] delete ticket face {}", id, e);
            return ResponseEntity.ok(ApiResponse.error(500, "Xóa thất bại."));
        }
    }

    // ── BOOKING PROOFS (file bằng chứng) ─────────────────────

    /**
     * Upload 1 file bằng chứng.
     *   ticketId = null → chung cả booking
     *   ticketId != null → riêng khách đó
     */
    @PostMapping(value = "/bookings/{id}/proofs", consumes = "multipart/form-data")
    public ResponseEntity<ApiResponse<BookingProofIO>> uploadProof(
            @PathVariable Long id,
            @RequestParam(value = "ticketId", required = false) Long ticketId,
            @RequestParam("file") MultipartFile file) {
        try {
            return ResponseEntity.ok(ApiResponse.success(
                    VmbMapper.toBookingProofIO(proofService.upload(id, ticketId, file)),
                    "Đã tải bằng chứng"));
        } catch (ToolsException e) {
            return ResponseEntity.ok(ApiResponse.error(400, e.getMessage()));
        } catch (Exception e) {
            log.error("[VMB] upload proof booking={} ticket={}", id, ticketId, e);
            return ResponseEntity.ok(ApiResponse.error(500, "Tải file thất bại."));
        }
    }

    @DeleteMapping("/proofs/{proofId}")
    public ResponseEntity<ApiResponse<Void>> deleteProof(@PathVariable Long proofId) {
        try {
            proofService.delete(proofId);
            return ResponseEntity.ok(ApiResponse.success(null, "Đã xóa"));
        } catch (ToolsException e) {
            return ResponseEntity.ok(ApiResponse.error(400, e.getMessage()));
        } catch (Exception e) {
            log.error("[VMB] delete proof {}", proofId, e);
            return ResponseEntity.ok(ApiResponse.error(500, "Xóa thất bại."));
        }
    }

    // ── PAID STATUS ─────────────────────────────────────────

    @PatchMapping("/tickets/{id}/paid")
    public ResponseEntity<ApiResponse<Void>> setPaid(@PathVariable Long id, @RequestBody Map<String, String> body) {
        try {
            service.setPaidStatus(id, body.getOrDefault("status", "PENDING"));
            return ResponseEntity.ok(ApiResponse.success(null, "OK"));
        } catch (ToolsException e) {
            return ResponseEntity.ok(ApiResponse.error(400, e.getMessage()));
        } catch (Exception e) {
            log.error("[VMB] set paid status {}", id, e);
            return ResponseEntity.ok(ApiResponse.error(500, "Cập nhật thất bại."));
        }
    }

    @PatchMapping("/bookings/{id}/refunded-paid")
    public ResponseEntity<ApiResponse<BookingIO>> setRefundedPaid(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        try {
            Object v = body.get("refundedPaid");
            boolean refunded = (v instanceof Boolean b) ? b : Boolean.parseBoolean(String.valueOf(v));
            return ResponseEntity.ok(ApiResponse.success(service.setRefundedPaid(id, refunded), "OK"));
        } catch (ToolsException e) {
            return ResponseEntity.ok(ApiResponse.error(400, e.getMessage()));
        } catch (Exception e) {
            log.error("[VMB] set refunded-paid {}", id, e);
            return ResponseEntity.ok(ApiResponse.error(500, "Cập nhật thất bại."));
        }
    }

    // ── 2026-12-08: HÃNG HOÀN / HỦY VÉ (khác kind=REFUND) ───────

    /**
     * Đánh dấu booking được hãng hoàn/hủy (vd delay). Multipart vì có thể kèm
     * biên bản (bắt buộc khi booking đã có hóa đơn phát hành).
     *   moneyBack : hãng đã hoàn tiền chưa (chỉ dùng khi đã thanh toán).
     *   note      : ghi chú (optional).
     *   record    : file biên bản (optional, bắt buộc khi có hóa đơn phát hành).
     */
    @PostMapping(value = "/bookings/{id}/airline-refund", consumes = "multipart/form-data")
    public ResponseEntity<ApiResponse<BookingIO>> markAirlineRefund(
            @PathVariable Long id,
            @RequestParam(value = "ticketIds", required = false) java.util.List<Long> ticketIds,
            @RequestParam(value = "note", required = false) String note) {
        try {
            return ResponseEntity.ok(ApiResponse.success(
                    service.markAirlineRefund(id, ticketIds, note), "Đã đánh dấu hủy vé"));
        } catch (ToolsException e) {
            return ResponseEntity.ok(ApiResponse.error(400, e.getMessage()));
        } catch (Exception e) {
            log.error("[VMB] mark airline-refund {}", id, e);
            return ResponseEntity.ok(ApiResponse.error(500, "Đánh dấu hủy vé thất bại."));
        }
    }

    /**
     * "HÃNG ĐÃ HOÀN" — 1 chiều: BẮT BUỘC biên bản (≥1, nhiều file), đã bật thì không sửa.
     * Xử lý sổ sách (ký quỹ VJ / công nợ HNH + trừ tiền khách).
     */
    @PostMapping(value = "/bookings/{id}/airline-refund/money-back", consumes = "multipart/form-data")
    public ResponseEntity<ApiResponse<BookingIO>> setRefundMoneyBack(
            @PathVariable Long id,
            @RequestParam(value = "records", required = false) List<MultipartFile> records) {
        try {
            return ResponseEntity.ok(ApiResponse.success(
                    service.setRefundMoneyBack(id, records), "OK"));
        } catch (ToolsException e) {
            return ResponseEntity.ok(ApiResponse.error(400, e.getMessage()));
        } catch (Exception e) {
            log.error("[VMB] set refund money-back {}", id, e);
            return ResponseEntity.ok(ApiResponse.error(500, "Cập nhật thất bại."));
        }
    }

    /**
     * "ĐÃ HOÀN KHÁCH" — 1 chiều: BẮT BUỘC ảnh bằng chứng (≥1, nhiều file), đã bật thì không sửa.
     * Thuần đánh dấu, không đụng sổ sách.
     */
    @PostMapping(value = "/bookings/{id}/airline-refund/customer-refunded", consumes = "multipart/form-data")
    public ResponseEntity<ApiResponse<BookingIO>> setCustomerRefunded(
            @PathVariable Long id,
            @RequestParam(value = "proofs", required = false) List<MultipartFile> proofs) {
        try {
            return ResponseEntity.ok(ApiResponse.success(
                    service.setCustomerRefunded(id, proofs), "OK"));
        } catch (ToolsException e) {
            return ResponseEntity.ok(ApiResponse.error(400, e.getMessage()));
        } catch (Exception e) {
            log.error("[VMB] set customer-refunded {}", id, e);
            return ResponseEntity.ok(ApiResponse.error(500, "Cập nhật thất bại."));
        }
    }

    // ── INVOICES ────────────────────────────────────────────

    /**
     * Tạo hóa đơn.
     * Params:
     *   status       : DRAFT | ISSUED | ADJUSTED
     *   note         : optional
     *   ticketIds    : repeated param (VD ?ticketIds=1&ticketIds=2). Không truyền = chung cả booking.
     *   draftFile / issuedFile / adjustmentFile / adjustmentRecordFile : file tương ứng
     */
    @PostMapping(value = "/bookings/{id}/invoices", consumes = "multipart/form-data")
    public ResponseEntity<ApiResponse<InvoiceIO>> createInvoice(
            @PathVariable Long id,
            @RequestParam("status") String status,
            @RequestParam(value = "note",      required = false) String note,
            @RequestParam(value = "invoiceNumbers", required = false) String invoiceNumbers,
            @RequestParam(value = "issuedDate",     required = false) Long issuedDate,
            @RequestParam(value = "ticketIds", required = false) List<Long> ticketIds,
            @RequestParam(value = "draftFile",            required = false) MultipartFile draft,
            @RequestParam(value = "issuedFile",           required = false) MultipartFile issued,
            @RequestParam(value = "adjustmentFile",       required = false) MultipartFile adj,
            @RequestParam(value = "adjustmentRecordFile", required = false) MultipartFile adjRec) {
        try {
            var inv = service.createInvoice(id, ticketIds == null ? new ArrayList<>() : ticketIds,
                    status, note, invoiceNumbers, issuedDate, draft, issued, adj, adjRec);
            return ResponseEntity.ok(ApiResponse.success(VmbMapper.toInvoiceIO(inv), "Đã tạo hóa đơn"));
        } catch (ToolsException e) {
            return ResponseEntity.ok(ApiResponse.error(400, e.getMessage()));
        } catch (Exception e) {
            log.error("[VMB] create invoice", e);
            return ResponseEntity.ok(ApiResponse.error(500, "Tạo hóa đơn thất bại."));
        }
    }

    /**
     * Update hóa đơn. Nếu bỏ trống {@code ticketIds} thì KHÔNG đổi. Để đổi
     * sang "chung cả booking" (empty set), gửi param {@code clearTicketIds=1}.
     */
    @PutMapping(value = "/invoices/{id}", consumes = "multipart/form-data")
    public ResponseEntity<ApiResponse<InvoiceIO>> updateInvoice(
            @PathVariable Long id,
            @RequestParam(value = "status",           required = false) String status,
            @RequestParam(value = "note",             required = false) String note,
            @RequestParam(value = "invoiceNumbers",   required = false) String invoiceNumbers,
            @RequestParam(value = "issuedDate",       required = false) Long issuedDate,
            @RequestParam(value = "ticketIds",        required = false) List<Long> ticketIds,
            @RequestParam(value = "clearTicketIds",   required = false) String clearTicketIds,
            @RequestParam(value = "draftFile",            required = false) MultipartFile draft,
            @RequestParam(value = "issuedFile",           required = false) MultipartFile issued,
            @RequestParam(value = "adjustmentFile",       required = false) MultipartFile adj,
            @RequestParam(value = "adjustmentRecordFile", required = false) MultipartFile adjRec) {
        try {
            List<Long> effectiveIds;
            if ("1".equals(clearTicketIds) || "true".equalsIgnoreCase(clearTicketIds)) {
                effectiveIds = new ArrayList<>(); // đổi thành chung cả booking
            } else {
                effectiveIds = ticketIds; // null = không đổi
            }
            var inv = service.updateInvoice(id, effectiveIds, status, note, invoiceNumbers, issuedDate, draft, issued, adj, adjRec);
            return ResponseEntity.ok(ApiResponse.success(VmbMapper.toInvoiceIO(inv), "Đã cập nhật"));
        } catch (ToolsException e) {
            return ResponseEntity.ok(ApiResponse.error(400, e.getMessage()));
        } catch (Exception e) {
            log.error("[VMB] update invoice {}", id, e);
            return ResponseEntity.ok(ApiResponse.error(500, "Cập nhật thất bại."));
        }
    }

    @PutMapping(value = "/invoices/{id}/files/{slot}", consumes = "multipart/form-data")
    public ResponseEntity<ApiResponse<InvoiceIO>> replaceInvoiceFile(
            @PathVariable Long id, @PathVariable String slot,
            @RequestParam("file") MultipartFile file) {
        try {
            var inv = service.replaceInvoiceFile(id, slot, file);
            return ResponseEntity.ok(ApiResponse.success(VmbMapper.toInvoiceIO(inv), "Đã thay file"));
        } catch (ToolsException e) {
            return ResponseEntity.ok(ApiResponse.error(400, e.getMessage()));
        } catch (Exception e) {
            log.error("[VMB] replace invoice file {}/{}", id, slot, e);
            return ResponseEntity.ok(ApiResponse.error(500, "Thay file thất bại."));
        }
    }

    @DeleteMapping("/invoices/{id}/files/{slot}")
    public ResponseEntity<ApiResponse<InvoiceIO>> deleteInvoiceFile(
            @PathVariable Long id, @PathVariable String slot) {
        try {
            var inv = service.deleteInvoiceFile(id, slot);
            return ResponseEntity.ok(ApiResponse.success(VmbMapper.toInvoiceIO(inv), "Đã xóa file"));
        } catch (ToolsException e) {
            return ResponseEntity.ok(ApiResponse.error(400, e.getMessage()));
        } catch (Exception e) {
            log.error("[VMB] delete invoice file {}/{}", id, slot, e);
            return ResponseEntity.ok(ApiResponse.error(500, "Xóa file thất bại."));
        }
    }

    @DeleteMapping("/invoices/{id}")
    public ResponseEntity<ApiResponse<Void>> deleteInvoice(@PathVariable Long id) {
        try {
            service.deleteInvoice(id);
            return ResponseEntity.ok(ApiResponse.success(null, "Đã xóa"));
        } catch (ToolsException e) {
            return ResponseEntity.ok(ApiResponse.error(400, e.getMessage()));
        } catch (Exception e) {
            log.error("[VMB] delete invoice {}", id, e);
            return ResponseEntity.ok(ApiResponse.error(500, "Xóa thất bại."));
        }
    }
}