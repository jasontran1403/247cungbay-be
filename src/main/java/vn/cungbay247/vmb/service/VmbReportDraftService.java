package vn.cungbay247.vmb.service;

import vn.cungbay247.tools.ToolsException;
import vn.cungbay247.vmb.dto.VmbInvoiceDraft;
import vn.cungbay247.vmb.entity.Booking;
import vn.cungbay247.vmb.entity.Ticket;
import vn.cungbay247.vmb.repository.BookingRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

@Service
@RequiredArgsConstructor
@Log4j2
public class VmbReportDraftService {

    private final BookingRepository bookingRepository;
    private final VmbInvoiceDraftService draftService;
    private final VmbVinvoiceService vinvoiceService;

    @Transactional(readOnly = true)
    public List<Map<String, Object>> buildReportDrafts(List<Long> bookingIds) {
        if (!vinvoiceService.isConfigured()) {
            throw new ToolsException("Chưa cấu hình tài khoản VinVoice Viettel.");
        }
        if (bookingIds == null || bookingIds.isEmpty()) {
            throw new ToolsException("Không có booking nào trong báo cáo.");
        }

        List<Map<String, Object>> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (Long id : bookingIds) {
            if (id == null) continue;
            Booking b = bookingRepository.findById(id).orElse(null);
            if (b == null) continue;

            String kind = unitKind(b);
            if (kind == null) continue;

            // 2026-12-18: Tách hóa đơn theo vé — GỘP cả 2 tầng tách (link cấp vé
            //   của GROUP + số nhóm invoiceSplitNo đặt tay trong booking) bằng
            //   partitionsOf, KHỚP với danh sách "Quản lý hóa đơn"
            //   (VmbInvoiceQueryService.toRows). Trước đây chỉ tách link cấp vé
            //   cho GROUP nên booking lẻ tách tay bị gộp 1 file ở báo cáo.
            List<Long> anchors = new ArrayList<>();
            var parts = draftService.partitionsOf(kind, b);
            if (!parts.isEmpty()) anchors.addAll(parts.keySet());
            if (anchors.isEmpty()) anchors.add(null);

            for (Long anchor : anchors) {
                String key = kind + ":" + b.getId() + ":" + (anchor == null ? "-" : anchor);
                if (!seen.add(key)) continue;

                VmbInvoiceDraft draft = draftService.buildInternal(kind, b, anchor);
                if (draft.getItems() == null || draft.getItems().isEmpty()) continue;

                List<String> codes = groupBookingCodes(kind, b);

                VmbInvoiceDraft.Party buyer = draft.getBuyer();
                String buyerName = buyer == null ? null
                        : (buyer.isCompany() ? buyer.getName() : buyer.getPersonName());

                Map<String, Object> unit = new LinkedHashMap<>();
                unit.put("bookingId", b.getId());
                unit.put("anchorTicketId", anchor);
                unit.put("kind", kind);
                unit.put("bookingCode", b.getBookingCode());
                unit.put("bookingCodes", codes);
                unit.put("buyerName", buyerName);
                unit.put("paxCount", draft.getTicketCount());
                // 2026-12-18: Tên file PDF dựng ở BE (nguồn chân lý duy nhất).
                //   Hóa đơn TÁCH (anchor != null) → "Draft-Invoice-<tên khách>-<số vé>.pdf".
                //   Hóa đơn chung → "Draft-Invoice-<id...>.pdf". FE ưu tiên field này
                //   cho hóa đơn tách, giữ quy ước cũ cho hóa đơn gộp nhiều booking.
                unit.put("fileName", VmbInvoiceDraftService.downloadFileName(draft, anchor != null));
                try {
                    unit.put("pdfBase64", vinvoiceService.createDraftPdfBase64(draft));
                } catch (ToolsException e) {
                    unit.put("error", e.getMessage());
                    log.error("[VMB] report-draft booking={} kind={} anchor={} -> {}",
                            b.getId(), kind, anchor, e.getMessage());
                }
                out.add(unit);
            }
        }
        return out;
    }

    private String unitKind(Booking b) {
        boolean isOwner = b.getInvoiceGroupId() != null && b.getInvoiceGroupId().equals(b.getId());
        if (isOwner) {
            return VmbInvoiceDraftService.KIND_GROUP;
        }
        boolean hasUnlinked = b.getTickets() != null && b.getTickets().stream()
                .anyMatch(t -> t.getLinkedBookingId() == null);
        return hasUnlinked ? VmbInvoiceDraftService.KIND_BOOKING : null;
    }

    private List<String> groupBookingCodes(String kind, Booking b) {
        LinkedHashSet<String> codes = new LinkedHashSet<>();
        if (b.getBookingCode() != null && !b.getBookingCode().isBlank()) {
            codes.add(b.getBookingCode());
        }
        if (VmbInvoiceDraftService.KIND_GROUP.equalsIgnoreCase(kind)) {
            for (Ticket t : draftService.ticketsFor(kind, b)) {
                Booking tb = t.getBooking();
                if (tb != null && tb.getBookingCode() != null && !tb.getBookingCode().isBlank()) {
                    codes.add(tb.getBookingCode());
                }
            }
        }
        return new ArrayList<>(codes);
    }
}