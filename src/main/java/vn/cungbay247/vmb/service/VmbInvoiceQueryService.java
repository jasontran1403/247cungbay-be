package vn.cungbay247.vmb.service;

import vn.cungbay247.vmb.controller.VmbMapper;
import vn.cungbay247.vmb.dto.VmbInvoiceDraft;
import vn.cungbay247.vmb.dto.VmbInvoiceRow;
import vn.cungbay247.vmb.entity.Booking;
import vn.cungbay247.vmb.entity.BookingPayment;
import vn.cungbay247.vmb.entity.Invoice;
import vn.cungbay247.vmb.repository.BookingPaymentRepository;
import vn.cungbay247.vmb.repository.VmbInvoiceListRepository;
import vn.cungbay247.vmb.repository.VmbPendingInvoiceRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * ── 2026-11-15 (v2) ─────────────────────────────────────────────────────
 * List hóa đơn theo ĐƠN VỊ HÓA ĐƠN (group), phân trang theo booking
 * (mới → cũ theo createdAt). Mỗi booking sinh TỐI ĐA 1 dòng:
 *   - owner của group (invoiceGroupId == id)        → 1 dòng kind=GROUP.
 *   - booking còn vé CHƯA link                       → 1 dòng kind=BOOKING.
 *   - member mà toàn bộ vé đã link sang owner        → KHÔNG sinh dòng.
 *
 * grandTotal + buyerDisplay suy từ {@link VmbInvoiceDraftService}. Trạng thái
 * ISSUED/DRAFT xác định theo invoice đã phát hành gắn với booking (nếu có).
 */
@Service
@RequiredArgsConstructor
public class VmbInvoiceQueryService {

    private final VmbInvoiceListRepository repo;
    private final VmbInvoiceDraftService draftService;
    private final BookingPaymentRepository paymentRepository;
    private final VmbPendingInvoiceRepository pendingRepository;

    @Transactional(readOnly = true)
    public Map<String, Object> search(String q, Long companyId, String passengers,
                                      Long fromDate, Long toDate,
                                      int page, int size) {
        String nq = (q == null || q.isBlank()) ? null : q.trim();
        List<String> pax = parsePassengers(passengers);
        int noPax = pax.isEmpty() ? 1 : 0;
        if (pax.isEmpty()) pax = List.of("~~NO-PASSENGER-FILTER~~");
        Pageable pageable = PageRequest.of(Math.max(0, page), size <= 0 ? 50 : size);
        Page<Booking> paged = repo.searchBookings(nq, companyId, noPax, pax, fromDate, toDate, pageable);

        List<VmbInvoiceRow> rows = new ArrayList<>();
        for (Booking b : paged.getContent()) {
            rows.addAll(toRows(b));
        }

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("content", rows);
        res.put("totalElements", paged.getTotalElements());
        res.put("totalPages", paged.getTotalPages());
        res.put("currentPage", paged.getNumber());
        return res;
    }

    private static List<String> parsePassengers(String raw) {
        if (raw == null || raw.isBlank()) return List.of();
        LinkedHashSet<String> out = new LinkedHashSet<>();
        for (String part : raw.split("\\|")) {
            String v = part.trim().replaceAll("\\s+", " ").toUpperCase(Locale.ROOT);
            if (!v.isEmpty()) out.add(v);
        }
        return new ArrayList<>(out);
    }

    /**
     * 1 booking → 0..N dòng hóa đơn.
     *   - owner GROUP tách theo vé (ticketPartitions)  → 1 dòng / nhóm vé.
     *   - owner GROUP gộp (không tách)                  → 1 dòng.
     *   - member còn vé chưa link                       → 1 dòng BOOKING.
     *   - member đã link hết                            → 0 dòng.
     */
    private List<VmbInvoiceRow> toRows(Booking b) {
        boolean isOwner = b.getInvoiceGroupId() != null && b.getInvoiceGroupId().equals(b.getId());
        List<VmbInvoiceRow> out = new ArrayList<>();
        String kind = isOwner
                ? VmbInvoiceDraftService.KIND_GROUP
                : VmbInvoiceDraftService.KIND_BOOKING;

        if (!isOwner) {
            boolean hasUnlinked = b.getTickets() != null && b.getTickets().stream()
                    .anyMatch(t -> t.getLinkedBookingId() == null);
            if (!hasUnlinked) return out;
        }

        // Tách theo link cấp vé (giữa các booking) và theo nhóm người dùng đặt
        // tay trong chính booking — mỗi nhóm là một dòng hóa đơn.
        var parts = draftService.partitionsOf(kind, b);
        if (parts.isEmpty()) {
            VmbInvoiceRow r = buildRow(b, kind, null);
            if (keepRow(r)) out.add(r);
        } else {
            for (Long anchor : parts.keySet()) {
                VmbInvoiceRow r = buildRow(b, kind, anchor);
                if (keepRow(r)) out.add(r);
            }
        }
        return out;
    }

    /**
     * 2026-12-10: Ẩn dòng hóa đơn NHÁP rỗng khỏi "Quản lý hóa đơn" — CHỈ áp dụng
     * cho hóa đơn nháp THUẦN (chưa phát hành & chưa đẩy lên VinVoice). Đây đúng là
     * trường hợp hủy trong ngày xuất vé / booking chưa xuất hóa đơn.
     *
     *   GIỮ (không ẩn) khi hóa đơn đã "có thật" ở một dạng nào đó:
     *     - ĐÃ PHÁT HÀNH (ISSUED/ADJUSTED) → giữ theo luật, chỉ thêm biên bản điều chỉnh.
     *     - ĐÃ ĐẨY nháp lên chờ phát hành (pendingPushed, có vmb_pending_invoice; xác
     *       nhận qua /invoices/check-pending) → hủy KHÔNG được làm mất hóa đơn.
     *   ẨN khi là nháp thuần + draft rỗng (hủy toàn bộ vé → ticketCount = 0).
     *   Hủy LẺ → draft còn vé (ticketCount > 0) → vẫn hiển thị, cập nhật số vé.
     */
    private static boolean keepRow(VmbInvoiceRow r) {
        if (r == null) return false;
        boolean issued = "ISSUED".equals(r.getStatus()) || "ADJUSTED".equals(r.getStatus());
        if (issued || r.isPendingPushed()) return true;
        Integer tc = r.getTicketCount();
        return tc != null && tc > 0;
    }

    private VmbInvoiceRow buildRow(Booking b, String kind, Long anchorTicketId) {
        VmbInvoiceDraft draft = draftService.buildInternal(kind, b, anchorTicketId);

        final java.util.Set<Long> subIds = anchorTicketId == null ? null
                : draftService.ticketsFor(kind, b, anchorTicketId).stream()
                .map(vn.cungbay247.vmb.entity.Ticket::getId)
                .collect(java.util.stream.Collectors.toSet());

        // Trạng thái: có invoice đã phát hành gắn đơn vị này? (tách theo vé thì
        //   invoice phải chứa vé của nhóm neo).
        String status = "DRAFT", invoiceNo = null, issuedUrl = null;
        Long issuedAt = null;
        if (b.getInvoices() != null) {
            for (Invoice inv : b.getInvoices()) {
                if ("ISSUED".equals(inv.getStatus()) || "ADJUSTED".equals(inv.getStatus())) {
                    if (subIds != null) {
                        boolean match = inv.getTickets() != null && inv.getTickets().stream()
                                .anyMatch(tk -> tk.getId() != null && subIds.contains(tk.getId()));
                        if (!match) continue;
                    }
                    status = inv.getStatus();
                    invoiceNo = inv.getInvoiceNumbers();
                    issuedUrl = VmbMapper.urlOf(inv.getIssuedFile());
                    issuedAt = inv.getIssuedDate() != null ? inv.getIssuedDate()
                            : (inv.getUpdatedAt() != null ? inv.getUpdatedAt() : inv.getCreatedAt());
                    break;
                }
            }
        }

        VmbInvoiceDraft.Party buyer = draft.getBuyer();
        boolean company = buyer != null && buyer.isCompany();

        boolean pendingPushed = pendingRepository
                .findUnit(b.getId(), kind, anchorTicketId).isPresent();

        // ── Ảnh thanh toán: biên nhận mới nhất (có ảnh) của booking neo ──
        //   Payment theo invoice nhưng đều thuộc booking này; lấy record mới
        //   nhất còn ảnh để FE mở preview khi hóa đơn đã thu.
        String paymentUrl = null;
        List<BookingPayment> pays = paymentRepository.findByBookingIdOrderByCreatedAtAsc(b.getId());
        if (pays != null) {
            for (int i = pays.size() - 1; i >= 0; i--) {
                String sn = pays.get(i).getStoredName();
                if (sn != null && !sn.isBlank()) { paymentUrl = VmbMapper.urlOf(sn); break; }
            }
        }

        return VmbInvoiceRow.builder()
                .bookingId(b.getId())
                .anchorTicketId(anchorTicketId)
                .kind(kind)
                .bookingCode(b.getBookingCode())
                .status(status)
                .invoiceNo(invoiceNo)
                .grandTotal(fmtVnd(draft.getGrandTotal()))
                .currency("VND")
                .createdAt(b.getCreatedAt())
                .buyerDisplay(buyerDisplay(buyer))
                .ticketCount(draft.getTicketCount())
                .issuedUrl(issuedUrl)
                .issuedAt(issuedAt)
                .paid("PAID".equals(b.getPaymentStatus()))
                .company(company)
                .companyName(company && buyer != null ? buyer.getName() : null)
                .paymentUrl(paymentUrl)
                .pendingPushed(pendingPushed)
                .build();
    }

    private static String buyerDisplay(VmbInvoiceDraft.Party buyer) {
        if (buyer == null) return "Khách lẻ";
        if (buyer.isCompany()) {
            return buyer.getName() != null && !buyer.getName().isBlank() ? buyer.getName() : "Công ty";
        }
        String n = buyer.getPersonName();
        return (n != null && !n.isBlank()) ? "Khách lẻ - " + n : "Khách lẻ";
    }

    /** long VND → "4.375.362". */
    private static String fmtVnd(long v) {
        return String.format(java.util.Locale.US, "%,d", v).replace(',', '.');
    }
}