package vn.cungbay247.vmb.service;

import vn.cungbay247.tools.ToolsException;
import vn.cungbay247.vmb.controller.VmbMapper;
import vn.cungbay247.vmb.dto.VmbDtos.*;
import vn.cungbay247.vmb.entity.Booking;
import vn.cungbay247.vmb.entity.BookingPayment;
import vn.cungbay247.vmb.entity.Invoice;
import vn.cungbay247.vmb.entity.Ticket;
import vn.cungbay247.vmb.entity.TicketFee;
import vn.cungbay247.vmb.repository.BookingPaymentRepository;
import vn.cungbay247.vmb.repository.BookingRepository;
import vn.cungbay247.vmb.repository.InvoiceRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Ghi nhận thanh toán theo HÓA ĐƠN. Rework 2026-10-12.
 *
 * ── Trạng thái ─────────────────────────────────────────
 * Mỗi Invoice có paidAmount + paymentStatus riêng. Booking.paymentStatus là
 * aggregate:
 *   - Không có invoice nào           → UNPAID (và FE sẽ chặn thu)
 *   - Mọi invoice đều PAID            → PAID
 *   - Có ít nhất 1 invoice PAID/PARTIAL mà chưa đủ hết → PARTIAL
 *   - Mọi invoice đều UNPAID          → UNPAID
 *
 * Σ(payments trên invoice) so với grandTotal của invoice (tính on-the-fly từ
 * các vé thuộc invoice + currency per fee).
 *
 * ── Thu batch ─────────────────────────────────────────
 * User chọn N booking + upload 1 ảnh. Service duyệt từng booking → với mỗi
 * invoice UNPAID/PARTIAL của booking, tạo 1 payment thu đủ phần còn thiếu.
 * File biên nhận share qua storedName.
 */
@Service
@RequiredArgsConstructor
@Log4j2
public class PaymentService {

    private final BookingRepository bookingRepo;
    private final InvoiceRepository invoiceRepo;
    private final BookingPaymentRepository paymentRepo;
    private final VmbStorageService storage;
    // 2026-11-16: Cộng tiền vào tài khoản (Tiền mặt / HD / VCB) khi thu.
    private final FinanceService financeService;

    // ── Thu 1 lần cho 1 HÓA ĐƠN ────────────────────

    @Transactional
    public PaymentIO recordPayment(Long invoiceId, String amount, String note,
                                   MultipartFile file, String username) {
        return recordPayment(invoiceId, amount, note, file, username, null);
    }

    /**
     * ── 2026-11-16 ─────────────────────────────────────────────
     * Overload có {@code accountCode}: tài khoản nhận tiền (CASH / HD / VCB).
     * Sau khi lưu phiếu thu, cộng đúng số tiền vào tài khoản đó + ghi 1 giao
     * dịch INCOME vào lịch sử tài chính.
     */
    @Transactional
    public PaymentIO recordPayment(Long invoiceId, String amount, String note,
                                   MultipartFile file, String username, String accountCode) {
        Invoice inv = invoiceRepo.findById(invoiceId)
                .orElseThrow(() -> new ToolsException("Không tìm thấy hóa đơn."));
        Booking b = inv.getBooking();

        double amt = parse(amount);
        if (!(amt > 0)) throw new ToolsException("Số tiền thu phải > 0.");

        long now = System.currentTimeMillis();
        BookingPayment p = BookingPayment.builder()
                .booking(b)
                .invoice(inv)
                .amount(amount.trim())
                .note(note == null ? null : note.trim())
                .createdAt(now)
                .createdBy(username)
                .build();

        if (file != null && !file.isEmpty()) {
            var stored = storage.store(file);
            p.setStoredName(stored.storedName());
            p.setOriginalName(stored.originalName());
            p.setContentType(stored.contentType());
            p.setSizeBytes(stored.size());
        }
        paymentRepo.save(p);

        recomputeInvoiceStatus(inv);
        invoiceRepo.save(inv);        // flush ngay, tránh stale khi recomputeStatus đọc lại
        recomputeStatus(b);
        bookingRepo.save(b);

        // 2026-11-16: Ghi vào tài chính (không rollback payment nếu lỗi).
        if (accountCode != null && !accountCode.isBlank()) {
            try {
                // 2026-11-17: Quy đổi về VNĐ theo tỷ giá booking trước khi cộng
                //   vào tài khoản. Vé USD → amount × exchangeRate; vé VNĐ → giữ nguyên.
                String vndAmount = toVndForFinance(amount, b.getCurrency(), b.getExchangeRate());
                financeService.income(accountCode, vndAmount,
                        "Thu booking " + (b.getBookingCode() == null ? "" : b.getBookingCode())
                                + (note == null || note.isBlank() ? "" : (" · " + note)),
                        b.getId(), username, p.getId());
            } catch (Exception e) {
                log.warn("[VMB] recordPayment: không ghi được vào tài chính ({}): {}",
                        accountCode, e.getMessage());
            }
        }

        return view(p);
    }

    // ── 2026-11-15: Hóa đơn nháp MẶC ĐỊNH ─────────────────────────────
    //   Hóa đơn nháp giờ lấy trực tiếp từ VinVoice (không upload nữa), nên
    //   MỌI booking coi như đã có hóa đơn nháp → cho thu tiền ngay, không bắt
    //   tạo/upload hóa đơn trước. Bản ghi Invoice chỉ còn để GẮN phiếu thu
    //   (FK invoice_id NOT NULL) + sau này phát hành thì cập nhật tại chỗ nên
    //   tiền đã thu không cần xử lý thêm.

    /**
     * ── 2026-11-20: Thu tiền theo TỪNG BOOKING (mỗi booking trả phần của mình) ──
     * 1 booking tạo hóa đơn cho CHÍNH vé của nó: 1 hóa đơn cho tập vé CHƯA link
     * + 1 hóa đơn cho tập vé ĐÃ link (nếu có). Hóa đơn booking chủ KHÔNG kéo vé
     * của member vào — link chỉ gộp HÓA ĐƠN PHÁT HÀNH (PDF), không gộp thanh toán.
     *
     * Hàm idempotent: phần nào đã có hoá đơn khớp đúng tập vé thì dùng lại;
     * dọn các hoá đơn nháp auto-tạo cũ (vd bản "chung cả booking") không khớp
     * phần nào và CHƯA thu, để không bị trùng/sai số.
     *
     * @return danh sách hoá đơn (entity) tương ứng phần cần thu của booking.
     */
    private List<Invoice> ensureBookingInvoices(Booking b) {
        long now = System.currentTimeMillis();
        List<Ticket> tickets = b.getTickets() == null ? List.of() : new ArrayList<>(b.getTickets());
        if (tickets.isEmpty()) return List.of();   // booking rỗng vé
        Set<Long> allIds = tickets.stream().map(Ticket::getId).collect(Collectors.toCollection(LinkedHashSet::new));

        // ── 2026-11-20 (fix cộng trùng "thu tiền hàng loạt") ───────────────────
        //   Vé đã được HÓA ĐƠN Ở BOOKING CHỦ nắm (cross-invoice qua bảng join
        //   vmb_invoice_ticket) thì KHÔNG tự tạo hóa đơn riêng cho booking member
        //   nữa. Trước đây booking chủ giữ hóa đơn phát hành gộp cả nhóm
        //   (vd 9.834.800) CÒN member vẫn auto-tạo 1 nháp cho phần của mình
        //   (6.547.400) → thu hàng loạt cộng cả hai = 16.382.200, và status
        //   member bị PARTIAL oan. Giờ: phần vé nào đã có hóa đơn ở booking khác
        //   cover → để booking chủ thu, member bỏ qua (không nhân đôi).
        Set<Long> coveredByOwner = new java.util.HashSet<>();
        for (Invoice ci : invoiceRepo.findCrossByBookingId(b.getId())) {
            if (ci.getTickets() == null) continue;
            for (Ticket t : ci.getTickets()) {
                if (t.getId() != null && allIds.contains(t.getId())) coveredByOwner.add(t.getId());
            }
        }

        // ── 2026-11-20: Thu tiền THEO TỪNG BOOKING (mỗi booking trả phần của mình) ──
        //   Link chỉ để gộp HÓA ĐƠN PHÁT HÀNH (1 PDF cho cả nhóm), KHÔNG gộp
        //   thanh toán. Vì vậy mỗi booking tạo hóa đơn cho CHÍNH vé của nó (kể cả
        //   vé đã link) — TRỪ những vé đã được booking chủ nắm hóa đơn ở trên.
        List<Ticket> unlinked = new ArrayList<>();
        List<Ticket> linked = new ArrayList<>();
        for (Ticket t : tickets) {
            if (coveredByOwner.contains(t.getId())) continue;   // chủ đã nắm → không tự thu nữa
            if (t.getLinkedBookingId() == null) unlinked.add(t); else linked.add(t);
        }
        List<List<Ticket>> parts = new ArrayList<>();
        if (!unlinked.isEmpty()) parts.add(unlinked);
        if (!linked.isEmpty()) parts.add(linked);
        // parts rỗng = mọi vé đã được booking chủ nắm hóa đơn → không tạo hóa đơn
        //   riêng cho member; vẫn chạy tiếp để DỌN các nháp auto cũ (nếu có).

        List<Invoice> existing = new ArrayList<>(b.getInvoices() == null ? List.of() : b.getInvoices());

        // ── An toàn: nếu booking ĐÃ có hoá đơn do NGƯỜI DÙNG tạo/tách (không
        //    phải bản auto "chung cả booking") thì TÔN TRỌNG, không tự tách lại.
        //    Chỉ auto-tách khi các hoá đơn hiện có đều là bản auto (hoặc chưa có).
        //    Nhờ đó gọi ensure nhiều lần vẫn an toàn (idempotent), và không phá
        //    hoá đơn công ty/đã phát hành của người dùng.
        boolean anyManual = existing.stream().anyMatch(inv -> !isAutoEligible(inv));
        if (anyManual) return existing;

        List<Invoice> result = new ArrayList<>();
        Set<Long> usedInvoiceIds = new java.util.HashSet<>();

        for (List<Ticket> part : parts) {
            Set<Long> wantIds = part.stream().map(Ticket::getId).collect(Collectors.toCollection(LinkedHashSet::new));
            boolean wholeBooking = wantIds.equals(allIds);     // phần = toàn bộ vé booking

            // Tìm hoá đơn hiện có khớp ĐÚNG tập vé này (empty set = chung cả booking).
            Invoice match = null;
            for (Invoice inv : existing) {
                if (inv.getId() != null && usedInvoiceIds.contains(inv.getId())) continue;
                if (resolveInvoiceTicketIds(inv, allIds).equals(wantIds)) { match = inv; break; }
            }
            if (match == null) {
                Invoice inv = Invoice.builder()
                        .booking(b).status("DRAFT").paymentStatus("UNPAID")
                        .createdAt(now).updatedAt(now)
                        .build();
                if (!wholeBooking) inv.getTickets().addAll(part);   // subset → ticket set tường minh
                invoiceRepo.save(inv);
                if (b.getInvoices() != null) b.getInvoices().add(inv);
                match = inv;
            }
            usedInvoiceIds.add(match.getId());
            recomputeInvoiceStatus(match);
            invoiceRepo.save(match);
            result.add(match);
        }

        // Dọn hoá đơn nháp auto-tạo CŨ không khớp phần nào & chưa thu & chưa phát hành
        // (vd bản "chung cả booking" tạo ở phiên trước khi chưa tách link).
        for (Invoice inv : existing) {
            if (inv.getId() != null && usedInvoiceIds.contains(inv.getId())) continue;
            boolean autoDraft = "DRAFT".equals(inv.getStatus())
                    && (inv.getInvoiceNumbers() == null || inv.getInvoiceNumbers().isBlank())
                    && inv.getDraftFile() == null && inv.getIssuedFile() == null
                    && inv.getSourceInvoiceId() == null;
            boolean unpaid = paymentRepo.findByInvoiceIdOrderByCreatedAtAsc(inv.getId()).isEmpty();
            if (autoDraft && unpaid) {
                if (b.getInvoices() != null) b.getInvoices().remove(inv);
                invoiceRepo.delete(inv);
            }
        }
        return result;
    }

    /**
     * Hoá đơn "auto chung cả booking" — được phép tự quản (tách/dọn): DRAFT,
     * ticket set rỗng (chung cả booking), không số/không file/không phải mirror,
     * CHƯA thu. Mọi hoá đơn khác (đã tách vé, có số, đã phát hành, có phiếu thu)
     * coi là của NGƯỜI DÙNG → không đụng vào.
     */
    private boolean isAutoEligible(Invoice inv) {
        if (!"DRAFT".equals(inv.getStatus())) return false;
        if (inv.getInvoiceNumbers() != null && !inv.getInvoiceNumbers().isBlank()) return false;
        if (inv.getDraftFile() != null || inv.getIssuedFile() != null) return false;
        if (inv.getSourceInvoiceId() != null) return false;
        if (inv.getTickets() != null && !inv.getTickets().isEmpty()) return false; // chỉ "chung cả booking"
        return inv.getId() == null || paymentRepo.findByInvoiceIdOrderByCreatedAtAsc(inv.getId()).isEmpty();
    }

    /** Tập id vé của hoá đơn (empty set = chung cả booking → trả toàn bộ vé). */
    private static Set<Long> resolveInvoiceTicketIds(Invoice inv, Set<Long> allBookingIds) {
        if (inv.getTickets() == null || inv.getTickets().isEmpty()) return new LinkedHashSet<>(allBookingIds);
        return inv.getTickets().stream().map(Ticket::getId).collect(Collectors.toCollection(LinkedHashSet::new));
    }

    /**
     * Đảm bảo booking có hóa đơn để thu tiền → trả về DANH SÁCH hoá đơn (IO):
     * 1 dòng cho phần vé chưa link + 1 dòng cho phần vé đã link (nếu có).
     */
    @Transactional
    public List<InvoiceIO> ensureBookingInvoicesIO(Long bookingId) {
        Booking b = bookingRepo.findById(bookingId)
                .orElseThrow(() -> new ToolsException("Không tìm thấy booking."));
        List<Invoice> invs = ensureBookingInvoices(b);
        recomputeStatus(b);          // giữ trạng thái booking nhất quán sau khi tạo/dọn hoá đơn
        bookingRepo.save(b);
        return invs.stream().map(inv -> VmbMapper.toInvoiceIO(inv, b)).collect(Collectors.toList());
    }

    // ══════════════════════════════════════════════════════
    //  THU TIỀN HÀNG LOẠT — THEO TỪNG BOOKING (2026-11-20)
    //  Mỗi booking trả PHẦN RIÊNG của mình dù dùng chung 1 hóa đơn nhóm:
    //  phiếu thu ghi vào hóa đơn (nhóm) nhưng gắn booking trả tiền, số tiền =
    //  phần vé của RIÊNG booking đó. Nhờ vậy cả booking chủ lẫn booking link
    //  đều chuyển ĐÃ THU, finance ghi từng booking, tổng không bị gộp.
    // ══════════════════════════════════════════════════════

    /**
     * Phần tiền của RIÊNG {@code payer} trong 1 hóa đơn (chỉ các vé thuộc payer),
     * quy về currency của payer. Hóa đơn "chung cả booking" (ticket set rỗng)
     * chỉ tính khi payer chính là booking chủ của hóa đơn.
     */
    public double invoicePortionForBooking(Invoice inv, Booking payer) {
        if (inv == null || payer == null) return 0;
        String cur = payer.getCurrency() == null ? "VND" : payer.getCurrency();
        double rate = parseNz(payer.getExchangeRate());
        Collection<Ticket> tickets;
        if (inv.getTickets() == null || inv.getTickets().isEmpty()) {
            if (inv.getBooking() == null || inv.getBooking().getId() == null
                    || !inv.getBooking().getId().equals(payer.getId())) return 0;
            tickets = payer.getTickets();
        } else {
            tickets = inv.getTickets();
        }
        if (tickets == null) return 0;
        double sum = 0;
        for (Ticket t : tickets) {
            Booking tb = t.getBooking();
            if (tb == null || tb.getId() == null || !tb.getId().equals(payer.getId())) continue;
            sum += parseNz(t.getBasePrice()) + parseNz(t.getCollectionFee()) + parseNz(t.getIssuanceFee());
            double hnh = parseNz(t.getHnhFee());
            if (hnh != 0) {
                if ("USD".equalsIgnoreCase(cur)) { if (rate > 0) sum += hnh / rate; }
                else sum += hnh;
            }
            if (t.getFees() != null) for (TicketFee f : t.getFees()) {
                double amt = parseNz(f.getAmount());
                String fc = f.getCurrency();
                if (fc == null || fc.isBlank()) fc = cur;
                if (fc.equalsIgnoreCase(cur)) sum += amt;
                else if ("USD".equalsIgnoreCase(cur) && "VND".equalsIgnoreCase(fc)) { if (rate > 0) sum += amt / rate; }
                else if ("VND".equalsIgnoreCase(cur) && "USD".equalsIgnoreCase(fc)) sum += amt * rate;
            }
        }
        return sum;
    }

    /** Tổng đã thu của 1 hóa đơn NHƯNG chỉ phần gắn với 1 booking cụ thể. */
    private double sumPaidForInvoiceByBooking(Long invoiceId, Long bookingId) {
        double s = 0;
        for (BookingPayment p : paymentRepo.findByInvoiceIdOrderByCreatedAtAsc(invoiceId)) {
            if (p.getBooking() != null && bookingId.equals(p.getBooking().getId()))
                s += parseNz(p.getAmount());
        }
        return s;
    }

    /** Các hóa đơn (unique) đang nắm vé của booking b: của chính b + hóa đơn nhóm ở booking chủ. */
    private List<Invoice> invoicesCoveringBooking(Booking b) {
        java.util.LinkedHashMap<Long, Invoice> all = new java.util.LinkedHashMap<>();
        for (Invoice inv : ensureBookingInvoices(b)) if (inv.getId() != null) all.put(inv.getId(), inv);
        for (Invoice inv : invoiceRepo.findCrossByBookingId(b.getId()))
            if (inv.getId() != null) all.putIfAbsent(inv.getId(), inv);
        return new ArrayList<>(all.values());
    }

    private BatchCollectRowIO buildCollectRow(Booking b, Invoice inv, double remain) {
        String cur = b.getCurrency() == null ? "VND" : b.getCurrency();
        double rate = parseNz(b.getExchangeRate());
        double remainVnd = "USD".equalsIgnoreCase(cur) && rate > 0 ? remain * rate : remain;

        java.util.List<String> names = new ArrayList<>();
        java.util.LinkedHashSet<String> otherCodes = new java.util.LinkedHashSet<>();
        boolean multiBooking = false;
        if (inv.getTickets() != null && !inv.getTickets().isEmpty()) {
            java.util.Set<Long> bookingSet = new java.util.HashSet<>();
            for (Ticket t : inv.getTickets()) {
                Booking tb = t.getBooking();
                Long tbId = tb == null ? null : tb.getId();
                if (tbId != null) bookingSet.add(tbId);
                if (tbId != null && tbId.equals(b.getId())) {
                    if (t.getPassengerName() != null && !t.getPassengerName().isBlank()) names.add(t.getPassengerName());
                } else if (tb != null && tb.getBookingCode() != null) {
                    otherCodes.add(tb.getBookingCode());
                }
            }
            multiBooking = bookingSet.size() > 1;
        } else if (b.getTickets() != null) {
            for (Ticket t : b.getTickets())
                if (t.getPassengerName() != null && !t.getPassengerName().isBlank()) names.add(t.getPassengerName());
        }

        return BatchCollectRowIO.builder()
                .bookingId(b.getId())
                .bookingCode(b.getBookingCode())
                .currency(cur)
                .exchangeRate(b.getExchangeRate())
                .invoiceId(inv.getId())
                .invoiceNumbers(inv.getInvoiceNumbers())
                .status(inv.getStatus())
                .remain(fmtVnLike(remain, cur))
                .remainVnd(remainVnd)
                .passengerNames(String.join(" · ", names))
                .shared(multiBooking)
                .otherBookingCodes(new ArrayList<>(otherCodes))
                .build();
    }

    /**
     * Xem trước thu hàng loạt: mỗi booking → 1 (hoặc nhiều) dòng, mỗi dòng là
     * phần RIÊNG của booking trong 1 hóa đơn còn phải thu.
     */
    @Transactional
    public List<BatchCollectRowIO> previewBatchCollect(List<Long> bookingIds) {
        if (bookingIds == null || bookingIds.isEmpty()) return List.of();
        List<BatchCollectRowIO> out = new ArrayList<>();
        for (Long bid : bookingIds) {
            Booking b = bookingRepo.findById(bid).orElse(null);
            if (b == null) continue;
            for (Invoice inv : invoicesCoveringBooking(b)) {
                double portion = invoicePortionForBooking(inv, b);
                double remain = portion - sumPaidForInvoiceByBooking(inv.getId(), b.getId());
                if (remain <= 0.5) continue;
                out.add(buildCollectRow(b, inv, remain));
            }
            recomputeStatus(b);
            bookingRepo.save(b);
        }
        return out;
    }

    /**
     * Thu hàng loạt theo từng booking. {@code bookingIds} và {@code invoiceIds}
     * là 2 danh sách SONG SONG (dòng i = thu phần của bookingIds[i] trong
     * invoiceIds[i]). Mỗi dòng ghi 1 phiếu thu = phần còn thiếu của riêng booking
     * đó trong hóa đơn, gắn đúng booking + cộng tài chính theo booking. Cuối cùng
     * tính lại trạng thái cho MỌI booking có vé trong các hóa đơn vừa thu (kể cả
     * booking chủ và các booking link) để tất cả cùng chuyển ĐÃ THU khi đủ.
     */
    @Transactional
    public List<PaymentIO> batchCollectPerBooking(List<Long> bookingIds, List<Long> invoiceIds,
                                                  String accountCode, String note,
                                                  MultipartFile file, String username) {
        if (bookingIds == null || bookingIds.isEmpty())
            throw new ToolsException("Chưa chọn dòng nào để thu.");
        if (invoiceIds == null || invoiceIds.size() != bookingIds.size())
            throw new ToolsException("Dữ liệu thu không hợp lệ.");

        long now = System.currentTimeMillis();
        String storedName = null, originalName = null, contentType = null;
        Long sizeBytes = null;
        if (file != null && !file.isEmpty()) {
            var stored = storage.store(file);
            storedName   = stored.storedName();
            originalName = stored.originalName();
            contentType  = stored.contentType();
            sizeBytes    = stored.size();
        }

        var out = new ArrayList<PaymentIO>();
        var affectedInvoices = new java.util.LinkedHashMap<Long, Invoice>();
        var recomputeBookingIds = new java.util.LinkedHashSet<Long>();

        for (int i = 0; i < bookingIds.size(); i++) {
            Booking b = bookingRepo.findById(bookingIds.get(i)).orElse(null);
            Invoice inv = invoiceRepo.findById(invoiceIds.get(i)).orElse(null);
            if (b == null || inv == null) continue;

            double portion = invoicePortionForBooking(inv, b);
            double remain = portion - sumPaidForInvoiceByBooking(inv.getId(), b.getId());
            if (remain <= 0.5) continue;

            String amtStr = fmtVnLike(remain, b.getCurrency());
            BookingPayment p = BookingPayment.builder()
                    .booking(b)
                    .invoice(inv)
                    .amount(amtStr)
                    .note(note == null || note.isBlank() ? "Thu hàng loạt" : note.trim())
                    .storedName(storedName)
                    .originalName(originalName)
                    .contentType(contentType)
                    .sizeBytes(sizeBytes)
                    .createdAt(now)
                    .createdBy(username)
                    .build();
            paymentRepo.save(p);

            affectedInvoices.putIfAbsent(inv.getId(), inv);
            recomputeBookingIds.add(b.getId());

            if (accountCode != null && !accountCode.isBlank()) {
                try {
                    String vndAmount = toVndForFinance(amtStr, b.getCurrency(), b.getExchangeRate());
                    financeService.income(accountCode, vndAmount,
                            "Thu booking " + (b.getBookingCode() == null ? "" : b.getBookingCode())
                                    + (note == null || note.isBlank() ? "" : (" · " + note)),
                            b.getId(), username, p.getId());
                } catch (Exception e) {
                    log.warn("[VMB] batchCollect: không ghi được tài chính ({}): {}", accountCode, e.getMessage());
                }
            }
            out.add(view(p));
        }

        // Tính lại trạng thái hóa đơn + MỌI booking có vé trong các hóa đơn đó.
        for (Invoice inv : affectedInvoices.values()) {
            recomputeInvoiceStatus(inv);
            invoiceRepo.save(inv);
            if (inv.getBooking() != null && inv.getBooking().getId() != null)
                recomputeBookingIds.add(inv.getBooking().getId());
            if (inv.getTickets() != null)
                for (Ticket t : inv.getTickets()) {
                    Booking tb = t.getBooking();
                    if (tb != null && tb.getId() != null) recomputeBookingIds.add(tb.getId());
                }
        }
        for (Long bid : recomputeBookingIds) {
            bookingRepo.findById(bid).ifPresent(bk -> { recomputeStatus(bk); bookingRepo.save(bk); });
        }
        return out;
    }

    // ── Thu batch: với mỗi booking thu ĐỦ từng invoice còn thiếu ──

    @Transactional
    public List<PaymentIO> batchPay(List<Long> bookingIds, String note,
                                    MultipartFile file, String username) {
        if (bookingIds == null || bookingIds.isEmpty())
            throw new ToolsException("Chưa chọn booking nào.");

        List<Booking> bookings = bookingRepo.findAllById(bookingIds);
        if (bookings.size() != bookingIds.size())
            throw new ToolsException("Có booking không tồn tại (đã bị xóa?).");

        long now = System.currentTimeMillis();

        String storedName = null, originalName = null, contentType = null;
        Long sizeBytes = null;
        if (file != null && !file.isEmpty()) {
            var stored = storage.store(file);
            storedName   = stored.storedName();
            originalName = stored.originalName();
            contentType  = stored.contentType();
            sizeBytes    = stored.size();
        }

        var out = new ArrayList<PaymentIO>();
        for (Booking b : bookings) {
            List<Invoice> invs = b.getInvoices();
            if (invs == null || invs.isEmpty()) {
                // 2026-11-15: không skip nữa — tự tạo hóa đơn nháp (tách link) rồi thu.
                invs = ensureBookingInvoices(b);
            }
            for (Invoice inv : invs) {
                double total  = invoiceGrandTotal(inv);
                double paid   = sumPaidForInvoice(inv.getId());
                double remain = total - paid;
                if (remain <= 0.5) continue;
                String amtStr = fmtVnLike(remain, b.getCurrency());
                BookingPayment p = BookingPayment.builder()
                        .booking(b)
                        .invoice(inv)
                        .amount(amtStr)
                        .note(note == null ? "Thu batch" : note.trim())
                        .storedName(storedName)
                        .originalName(originalName)
                        .contentType(contentType)
                        .sizeBytes(sizeBytes)
                        .createdAt(now)
                        .createdBy(username)
                        .build();
                paymentRepo.save(p);
                recomputeInvoiceStatus(inv);
                invoiceRepo.save(inv);
                out.add(view(p));
            }
            recomputeStatus(b);
            bookingRepo.save(b);
        }
        return out;
    }

    // ── Xóa 1 payment ──────────────────────────────────

    @Transactional
    public void deletePayment(Long paymentId) {
        // 2026-11-20: idempotent — phiếu thu có thể đã bị xoá do cascade nhóm
        //   (vd FE lặp xoá từng phiếu). Không tìm thấy → coi như đã xong.
        BookingPayment p = paymentRepo.findById(paymentId).orElse(null);
        if (p == null) return;
        Invoice inv = p.getInvoice();

        // ── 2026-11-20: Bỏ thu booking chủ → BỎ LUÔN THU CỦA BOOKING LINK ──────
        //   Hóa đơn NHÓM (vé của nhiều booking) được thu theo từng booking (mỗi
        //   booking 1 phiếu). Khi xoá 1 phiếu trên hóa đơn nhóm, xoá LUÔN mọi
        //   phiếu còn lại của hóa đơn đó, để không booking link nào bị kẹt ở
        //   trạng thái "đã thu một phần" (màu cam). Hóa đơn thường (1 booking)
        //   giữ nguyên: chỉ xoá đúng phiếu được chọn.
        List<BookingPayment> toDelete = new ArrayList<>();
        if (inv != null && isSharedInvoice(inv)) {
            toDelete.addAll(paymentRepo.findByInvoiceIdOrderByCreatedAtAsc(inv.getId()));
        } else {
            toDelete.add(p);
        }

        var recomputeBookingIds = new java.util.LinkedHashSet<Long>();
        for (BookingPayment pay : toDelete) {
            if (pay.getBooking() != null && pay.getBooking().getId() != null)
                recomputeBookingIds.add(pay.getBooking().getId());

            // Hoàn trả tài chính trước khi xoá (trừ lại số VNĐ đã cộng + ghi "Hoàn trả").
            try {
                financeService.reversePaymentCredit(pay.getId(), resolveUsername());
            } catch (Exception e) {
                log.warn("[VMB] deletePayment: không hoàn trả được tài chính (payment {}): {}",
                        pay.getId(), e.getMessage());
            }
            String storedName = pay.getStoredName();
            paymentRepo.delete(pay);
            paymentRepo.flush();   // flush để countByStoredName chính xác (ảnh dùng chung)
            if (storedName != null && paymentRepo.countByStoredName(storedName) == 0) {
                storage.delete(storedName);
            }
        }

        if (inv != null) {
            recomputeInvoiceStatus(inv);
            invoiceRepo.save(inv);
            // Mọi booking có vé trong hóa đơn (chủ + link) cần tính lại trạng thái.
            if (inv.getBooking() != null && inv.getBooking().getId() != null)
                recomputeBookingIds.add(inv.getBooking().getId());
            if (inv.getTickets() != null)
                for (Ticket t : inv.getTickets()) {
                    Booking tb = t.getBooking();
                    if (tb != null && tb.getId() != null) recomputeBookingIds.add(tb.getId());
                }
        }
        for (Long bid : recomputeBookingIds) {
            bookingRepo.findById(bid).ifPresent(bk -> { recomputeStatus(bk); bookingRepo.save(bk); });
        }
    }

    /** Hóa đơn "dùng chung" — có vé của NHIỀU booking (hóa đơn nhóm). */
    private boolean isSharedInvoice(Invoice inv) {
        if (inv.getTickets() == null || inv.getTickets().isEmpty()) return false;
        java.util.Set<Long> bids = new java.util.HashSet<>();
        for (Ticket t : inv.getTickets()) {
            Booking tb = t.getBooking();
            if (tb != null && tb.getId() != null) {
                bids.add(tb.getId());
                if (bids.size() > 1) return true;
            }
        }
        return false;
    }

    // ── List payments của 1 BOOKING (gộp mọi invoice) ──

    @Transactional(readOnly = true)
    public List<PaymentIO> listByBooking(Long bookingId) {
        return paymentRepo.findByBookingIdOrderByCreatedAtAsc(bookingId).stream()
                .map(PaymentService::view).toList();
    }

    /** 2026-10-12: List payments của 1 HÓA ĐƠN. */
    @Transactional(readOnly = true)
    public List<PaymentIO> listByInvoice(Long invoiceId) {
        return paymentRepo.findByInvoiceIdOrderByCreatedAtAsc(invoiceId).stream()
                .map(PaymentService::view).toList();
    }

    // ══════════════════════════════════════════════════════
    //  CHUYỂN PHIẾU THU GIỮA 2 HÓA ĐƠN
    // ══════════════════════════════════════════════════════

    /**
     * ── 2026-11-11 ────────────────────────────────────────
     * Chuyển toàn bộ phiếu thu của hóa đơn {@code fromInvoiceId} sang hóa đơn
     * {@code to}.
     *
     * Dùng khi người dùng đã THU TIỀN trên hóa đơn nháp rồi mới phát hành hóa
     * đơn chính thức: tiền phải theo hóa đơn mới, hóa đơn nháp bị bỏ đi.
     *
     * Trước đây FE gọi thẳng deleteInvoice cho bản nháp, nhưng khóa ngoại
     * {@code vmb_booking_payment.invoice_id} là NOT NULL nên DB chặn; lỗi đó
     * bị nuốt ở FE khiến booking tồn tại 2 hóa đơn cho cùng tập vé, tổng phải
     * thu nhân đôi và không bao giờ đủ tiền.
     *
     * @return số phiếu thu đã chuyển
     */
    @Transactional
    public int transferPayments(Long fromInvoiceId, Invoice to) {
        if (fromInvoiceId == null || to == null) return 0;
        if (fromInvoiceId.equals(to.getId())) return 0;
        List<BookingPayment> pays = paymentRepo.findByInvoiceIdOrderByCreatedAtAsc(fromInvoiceId);
        for (BookingPayment p : pays) {
            p.setInvoice(to);
            paymentRepo.save(p);
        }
        if (!pays.isEmpty()) paymentRepo.flush();
        return pays.size();
    }

    // ══════════════════════════════════════════════════════
    //  STATUS RECOMPUTE
    // ══════════════════════════════════════════════════════

    /**
     * Tính lại paidAmount + paymentStatus cho 1 Invoice.
     */
    public void recomputeInvoiceStatus(Invoice inv) {
        if (inv == null) return;
        double sum = sumPaidForInvoice(inv.getId());
        String currency = inv.getBooking() != null ? inv.getBooking().getCurrency() : "VND";
        inv.setPaidAmount(fmtVnLike(sum, currency));

        double total = invoiceGrandTotal(inv);
        String status;
        if (total <= 0.5)              status = "PAID";
        else if (sum <= 0)             status = "UNPAID";
        else if (sum + 0.5 < total)    status = "PARTIAL";
        else                           status = "PAID";
        inv.setPaymentStatus(status);
        inv.setUpdatedAt(System.currentTimeMillis());
    }

    /**
     * Tính lại paidAmount + paymentStatus cho Booking (aggregate các invoice).
     *   - Booking có GRAND TOTAL = 0 → PAID ngay (không cần invoice, không cần payment).
     *   - Không có invoice (và total > 0) → UNPAID
     *   - Mọi invoice đều PAID → PAID
     *   - Có payment một phần → PARTIAL
     *
     * paidAmount = tổng toàn bộ payments của booking (format VN).
     */
    public void recomputeStatus(Booking b) {
        double sum = 0;
        for (BookingPayment p : paymentRepo.findByBookingIdOrderByCreatedAtAsc(b.getId())) {
            sum += parseNz(p.getAmount());
        }
        b.setPaidAmount(fmtVnLike(sum, b.getCurrency()));

        // 2026-10-13: Booking tổng = 0 (chưa có vé, hoặc tất cả giá/phí đều 0)
        // → auto PAID, không cần tạo hóa đơn hay thu tiền. Phục vụ các booking
        // dịch vụ miễn phí / booking chỉ để quản lý mặt vé.
        double bookingTotal = bookingGrandTotal(b);
        if (bookingTotal <= 0.5) {
            b.setPaymentStatus("PAID");
            b.setUpdatedAt(System.currentTimeMillis());
            return;
        }

        // ── 2026-11-12 cross-booking cấp vé ───────────────────────────────
        //   Status booking phụ thuộc cả invoice "của mình" lẫn invoice ở
        //   booking chủ (join qua vmb_invoice_ticket.ticket_id → b's tickets).
        List<Invoice> own = b.getInvoices() == null ? java.util.Collections.emptyList() : b.getInvoices();
        List<Invoice> cross = invoiceRepo.findCrossByBookingId(b.getId());
        java.util.LinkedHashMap<Long, Invoice> all = new java.util.LinkedHashMap<>();
        for (Invoice inv : own) if (inv.getId() != null) all.put(inv.getId(), inv);
        for (Invoice inv : cross) if (inv.getId() != null) all.putIfAbsent(inv.getId(), inv);

        String status;
        if (all.isEmpty()) {
            // Không có hóa đơn & total > 0 → chưa thu được → UNPAID. FE chặn nút Thu.
            status = "UNPAID";
        } else {
            boolean allPaid = true;
            boolean anyPaid = false;
            for (Invoice inv : all.values()) {
                recomputeInvoiceStatus(inv);
                invoiceRepo.save(inv);     // flush để lần đọc sau chắc chắn thấy state mới
                String s = inv.getPaymentStatus();
                if (!"PAID".equals(s))     allPaid = false;
                if ("PAID".equals(s) || "PARTIAL".equals(s)) anyPaid = true;
            }
            if (allPaid)       status = "PAID";
            else if (anyPaid)  status = "PARTIAL";
            else               status = "UNPAID";
        }
        b.setPaymentStatus(status);
        b.setUpdatedAt(System.currentTimeMillis());
    }

    /**
     * Grand total của toàn booking (mọi vé), quy về booking.currency.
     * Fees khác currency được convert qua booking.exchangeRate.
     */
    public double bookingGrandTotal(Booking b) {
        if (b == null || b.getTickets() == null) return 0;
        String bookingCur = b.getCurrency() == null ? "VND" : b.getCurrency();
        double rate = parseNz(b.getExchangeRate());
        double sum = 0;
        for (Ticket t : b.getTickets()) {
            sum += parseNz(t.getBasePrice())
                    + parseNz(t.getCollectionFee())
                    + parseNz(t.getIssuanceFee());
            // 2026-11-07: hnh_fee luôn VND — quy đổi về bookingCur nếu cần
            double hnh = parseNz(t.getHnhFee());
            if (hnh != 0) {
                if ("USD".equalsIgnoreCase(bookingCur)) {
                    if (rate > 0) sum += hnh / rate;
                } else {
                    sum += hnh;
                }
            }
            for (TicketFee f : t.getFees()) {
                double amt = parseNz(f.getAmount());
                String fc = f.getCurrency();
                if (fc == null || fc.isBlank()) fc = bookingCur;
                if (fc.equalsIgnoreCase(bookingCur)) sum += amt;
                else if ("USD".equalsIgnoreCase(bookingCur) && "VND".equalsIgnoreCase(fc)) {
                    if (rate > 0) sum += amt / rate;
                } else if ("VND".equalsIgnoreCase(bookingCur) && "USD".equalsIgnoreCase(fc)) {
                    sum += amt * rate;
                }
            }
        }
        return sum;
    }

    private double sumPaidForInvoice(Long invoiceId) {
        double s = 0;
        for (BookingPayment p : paymentRepo.findByInvoiceIdOrderByCreatedAtAsc(invoiceId)) {
            s += parseNz(p.getAmount());
        }
        return s;
    }

    // ══════════════════════════════════════════════════════
    //  INVOICE GRAND TOTAL (currency-aware)
    // ══════════════════════════════════════════════════════

    /**
     * Tổng tiền của 1 hóa đơn, QUY về booking.currency để so với payment.
     *
     * Resolve danh sách vé:
     *   - inv.tickets rỗng → mọi vé của booking.
     *   - inv.tickets có → subset đó.
     *
     * Với mỗi vé: basePrice + collectionFee + issuanceFee (booking.currency) +
     * Σ fee.amount quy đổi về booking.currency theo fee.currency:
     *   - fee.currency == booking.currency hoặc null → cộng thẳng
     *   - fee.currency != booking.currency → quy đổi qua booking.exchangeRate
     *     (nhân nếu booking USD cộng fee VND cần chia; chia nếu ngược)
     */
    public double invoiceGrandTotal(Invoice inv) {
        if (inv == null) return 0;
        Booking b = inv.getBooking();
        String bookingCur = b.getCurrency() == null ? "VND" : b.getCurrency();
        double rate = parseNz(b.getExchangeRate()); // 1 USD = ? VND
        Collection<Ticket> tickets;
        if (inv.getTickets() == null || inv.getTickets().isEmpty()) {
            tickets = b.getTickets();
        } else {
            tickets = inv.getTickets();
        }
        if (tickets == null) return 0;

        double sumBooking = 0;
        for (Ticket t : tickets) {
            sumBooking += parseNz(t.getBasePrice())
                    + parseNz(t.getCollectionFee())
                    + parseNz(t.getIssuanceFee());
            // 2026-11-07: hnh_fee luôn VND — quy đổi về bookingCur nếu cần
            double hnh = parseNz(t.getHnhFee());
            if (hnh != 0) {
                if ("USD".equalsIgnoreCase(bookingCur)) {
                    if (rate > 0) sumBooking += hnh / rate;
                } else {
                    sumBooking += hnh;
                }
            }
            for (TicketFee f : t.getFees()) {
                double amt = parseNz(f.getAmount());
                String fCur = f.getCurrency();
                if (fCur == null || fCur.isBlank()) fCur = bookingCur;
                if (fCur.equalsIgnoreCase(bookingCur)) {
                    sumBooking += amt;
                } else if ("USD".equalsIgnoreCase(bookingCur) && "VND".equalsIgnoreCase(fCur)) {
                    // Booking USD, fee VND → quy VND → USD = amt / rate
                    if (rate > 0) sumBooking += amt / rate;
                } else if ("VND".equalsIgnoreCase(bookingCur) && "USD".equalsIgnoreCase(fCur)) {
                    // Booking VND, fee USD → quy USD → VND = amt * rate
                    sumBooking += amt * rate;
                }
            }
        }
        return sumBooking;
    }

    // ══════════════════════════════════════════════════════
    //  Parse / format helpers (giữ nguyên)
    // ══════════════════════════════════════════════════════

    private static double parse(String s) {
        double n = parseNz(s);
        if (Double.isNaN(n)) throw new ToolsException("Số tiền không hợp lệ: " + s);
        return n;
    }

    private static double parseNz(String s) {
        if (s == null || s.isBlank()) return 0;
        String t = s.trim();
        int lastComma = t.lastIndexOf(',');
        int lastDot   = t.lastIndexOf('.');
        String normalized;
        if (lastComma >= 0) {
            if (lastComma > lastDot) normalized = t.replace(".", "").replace(",", ".");
            else                     normalized = t.replace(",", "");
        } else if (lastDot >= 0) {
            int dotCount = t.length() - t.replace(".", "").length();
            int afterDot = t.length() - lastDot - 1;
            if (dotCount > 1 || (afterDot == 3 && lastDot > 0)) normalized = t.replace(".", "");
            else                                                normalized = t;
        } else {
            normalized = t;
        }
        try {
            return Double.parseDouble(normalized);
        } catch (NumberFormatException e) {
            return Double.NaN;
        }
    }

    private static String fmtVnLike(double v, String currency) {
        int digits = "USD".equals(currency) ? 2 : 0;
        String abs = String.format(Locale.US, "%." + digits + "f", Math.abs(v));
        String[] parts = abs.split("\\.");
        String whole = parts[0].replaceAll("\\B(?=(\\d{3})+(?!\\d))", ".");
        String body = parts.length > 1 ? whole + "," + parts[1] : whole;
        return v < 0 ? "-" + body : body;
    }

    /**
     * 2026-11-17: Quy số tiền thu (theo đơn vị của booking) về VNĐ để cộng vào
     * tài khoản tài chính. VNĐ (hoặc currency rỗng) → giữ nguyên; ngoại tệ →
     * nhân tỷ giá booking. Trả về chuỗi số nguyên VNĐ (income sẽ tự format).
     */
    private static String toVndForFinance(String amount, String currency, String exchangeRate) {
        double amt = parseNz(amount);
        boolean isVnd = currency == null || currency.isBlank() || "VND".equalsIgnoreCase(currency);
        double rate = isVnd ? 1 : parseNz(exchangeRate);
        if (rate <= 0) rate = 1; // tỷ giá thiếu → coi như 1 để không mất tiền
        double vnd = amt * rate;
        return String.valueOf(Math.round(vnd));
    }

    private static String resolveUsername() {
        try {
            var auth = org.springframework.security.core.context.SecurityContextHolder
                    .getContext().getAuthentication();
            return auth != null ? auth.getName() : null;
        } catch (Exception e) {
            return null;
        }
    }

    public static PaymentIO view(BookingPayment p) {
        return PaymentIO.builder()
                .id(p.getId())
                .bookingId(p.getBooking().getId())
                .invoiceId(p.getInvoice() != null ? p.getInvoice().getId() : null)
                .amount(p.getAmount())
                .note(p.getNote())
                .fileUrl(p.getStoredName() == null ? null : ("/vmb-files/" + p.getStoredName()))
                .fileOriginal(p.getOriginalName())
                .createdAt(p.getCreatedAt())
                .createdBy(p.getCreatedBy())
                .build();
    }
}