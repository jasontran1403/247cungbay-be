package vn.cungbay247.vmb.controller;

import vn.cungbay247.common.response.ApiResponse;
import vn.cungbay247.tools.ToolsException;
import vn.cungbay247.vmb.dto.VmbDtos.*;
import vn.cungbay247.vmb.service.PaymentService;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

/**
 * Endpoint thanh toán — rework 2026-10-12 (invoice-level).
 *
 *   POST   /invoices/{id}/payments           — thu 1 lần cho 1 HÓA ĐƠN
 *   GET    /invoices/{id}/payments           — lịch sử thu của 1 HÓA ĐƠN
 *   GET    /bookings/{id}/payments           — lịch sử thu của 1 BOOKING (gộp)
 *   POST   /bookings/pay-batch               — thu batch (gộp invoice còn thiếu
 *                                              của mỗi booking)
 *   DELETE /payments/{id}                    — xóa 1 phiếu thu
 */
@RestController
@RequestMapping("/api/tools/vmb")
@RequiredArgsConstructor
@Log4j2
public class PaymentController {

    private final PaymentService service;

    @PostMapping(value = "/invoices/{id}/payments", consumes = "multipart/form-data")
    public ResponseEntity<ApiResponse<PaymentIO>> payInvoice(
            @PathVariable Long id,
            @RequestParam("amount") String amount,
            @RequestParam(value = "note", required = false) String note,
            @RequestParam(value = "accountCode", required = false) String accountCode,
            @RequestParam(value = "file", required = false) MultipartFile file) {
        try {
            String user = resolveUsername();
            return ResponseEntity.ok(ApiResponse.success(
                    service.recordPayment(id, amount, note, file, user, accountCode), "Đã ghi nhận"));
        } catch (ToolsException e) {
            return ResponseEntity.ok(ApiResponse.error(400, e.getMessage()));
        } catch (Exception e) {
            log.error("[VMB] pay invoice {}", id, e);
            return ResponseEntity.ok(ApiResponse.error(500, "Ghi nhận thanh toán thất bại."));
        }
    }

    /**
     * 2026-11-15: Đảm bảo booking có hóa đơn nháp để thu tiền (tạo mặc định nếu
     * chưa có) → trả về hóa đơn cho FE mở PaymentModal. Thay cho việc chặn
     * "chưa có hóa đơn thì không thu được".
     */
    @PostMapping("/bookings/{id}/ensure-invoice")
    public ResponseEntity<ApiResponse<List<InvoiceIO>>> ensureInvoice(@PathVariable Long id) {
        try {
            return ResponseEntity.ok(ApiResponse.success(
                    service.ensureBookingInvoicesIO(id), "OK"));
        } catch (ToolsException e) {
            return ResponseEntity.ok(ApiResponse.error(400, e.getMessage()));
        } catch (Exception e) {
            log.error("[VMB] ensure invoice booking {}", id, e);
            return ResponseEntity.ok(ApiResponse.error(500, "Không tạo được hóa đơn để thu tiền."));
        }
    }

    @PostMapping(value = "/bookings/pay-batch", consumes = "multipart/form-data")
    public ResponseEntity<ApiResponse<List<PaymentIO>>> batch(
            @RequestParam("bookingIds") List<Long> bookingIds,
            @RequestParam(value = "note", required = false) String note,
            @RequestParam(value = "file", required = false) MultipartFile file) {
        try {
            String user = resolveUsername();
            return ResponseEntity.ok(ApiResponse.success(
                    service.batchPay(bookingIds, note, file, user), "Đã ghi nhận batch"));
        } catch (ToolsException e) {
            return ResponseEntity.ok(ApiResponse.error(400, e.getMessage()));
        } catch (Exception e) {
            log.error("[VMB] batch pay {} bookings", bookingIds == null ? 0 : bookingIds.size(), e);
            return ResponseEntity.ok(ApiResponse.error(500, "Ghi nhận batch thất bại."));
        }
    }

    /**
     * 2026-11-20: Xem trước thu hàng loạt THEO TỪNG BOOKING — mỗi booking 1 dòng
     * (phần riêng của nó trong hóa đơn, kể cả hóa đơn nhóm ở booking chủ).
     */
    @PostMapping(value = "/bookings/collect-preview", consumes = "multipart/form-data")
    public ResponseEntity<ApiResponse<List<BatchCollectRowIO>>> collectPreview(
            @RequestParam("bookingIds") List<Long> bookingIds) {
        try {
            return ResponseEntity.ok(ApiResponse.success(
                    service.previewBatchCollect(bookingIds), "OK"));
        } catch (ToolsException e) {
            return ResponseEntity.ok(ApiResponse.error(400, e.getMessage()));
        } catch (Exception e) {
            log.error("[VMB] collect preview {}", bookingIds, e);
            return ResponseEntity.ok(ApiResponse.error(500, "Không tải được dữ liệu thu."));
        }
    }

    /**
     * 2026-11-20: Thu hàng loạt theo từng booking. bookingIds[i] trả phần của nó
     * trong invoiceIds[i]. Cả booking chủ lẫn booking link đều được ghi nhận.
     */
    @PostMapping(value = "/bookings/collect-batch", consumes = "multipart/form-data")
    public ResponseEntity<ApiResponse<List<PaymentIO>>> collectBatch(
            @RequestParam("bookingIds") List<Long> bookingIds,
            @RequestParam("invoiceIds") List<Long> invoiceIds,
            @RequestParam(value = "accountCode", required = false) String accountCode,
            @RequestParam(value = "note", required = false) String note,
            @RequestParam(value = "file", required = false) MultipartFile file) {
        try {
            String user = resolveUsername();
            return ResponseEntity.ok(ApiResponse.success(
                    service.batchCollectPerBooking(bookingIds, invoiceIds, accountCode, note, file, user),
                    "Đã ghi nhận"));
        } catch (ToolsException e) {
            return ResponseEntity.ok(ApiResponse.error(400, e.getMessage()));
        } catch (Exception e) {
            log.error("[VMB] collect batch {} dòng", bookingIds == null ? 0 : bookingIds.size(), e);
            return ResponseEntity.ok(ApiResponse.error(500, "Ghi nhận thu hàng loạt thất bại."));
        }
    }

    @GetMapping("/invoices/{id}/payments")
    public ResponseEntity<ApiResponse<List<PaymentIO>>> listByInvoice(@PathVariable Long id) {
        try {
            return ResponseEntity.ok(ApiResponse.success(service.listByInvoice(id), "OK"));
        } catch (Exception e) {
            log.error("[VMB] list payments by invoice {}", id, e);
            return ResponseEntity.ok(ApiResponse.error(500, "Không tải được lịch sử thu."));
        }
    }

    @GetMapping("/bookings/{id}/payments")
    public ResponseEntity<ApiResponse<List<PaymentIO>>> list(@PathVariable Long id) {
        try {
            return ResponseEntity.ok(ApiResponse.success(service.listByBooking(id), "OK"));
        } catch (Exception e) {
            log.error("[VMB] list payments {}", id, e);
            return ResponseEntity.ok(ApiResponse.error(500, "Không tải được lịch sử thu."));
        }
    }

    @DeleteMapping("/payments/{id}")
    public ResponseEntity<ApiResponse<Void>> delete(@PathVariable Long id) {
        try {
            service.deletePayment(id);
            return ResponseEntity.ok(ApiResponse.success(null, "Đã xóa phiếu thu"));
        } catch (ToolsException e) {
            return ResponseEntity.ok(ApiResponse.error(400, e.getMessage()));
        } catch (Exception e) {
            log.error("[VMB] delete payment {}", id, e);
            return ResponseEntity.ok(ApiResponse.error(500, "Xóa phiếu thu thất bại."));
        }
    }

    private static String resolveUsername() {
        try {
            var auth = SecurityContextHolder.getContext().getAuthentication();
            return auth != null ? auth.getName() : null;
        } catch (Exception e) {
            return null;
        }
    }
}