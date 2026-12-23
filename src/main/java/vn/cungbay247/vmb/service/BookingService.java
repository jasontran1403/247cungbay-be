package vn.cungbay247.vmb.service;

import vn.cungbay247.tools.ToolsException;
import vn.cungbay247.vmb.dto.VmbDtos.*;
import vn.cungbay247.vmb.entity.*;
import vn.cungbay247.vmb.enumtype.VmbFeeType;
import vn.cungbay247.vmb.repository.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.util.*;

/**
 * Nghiệp vụ cho tab Vé máy bay.
 *
 * ── Hydrate collections ─────────────────────────────────────
 * Đọc size() các collection lazy để trigger batch fetch (@BatchSize).
 * Sau refactor 2026-09-19, thêm hydrate cho: ticket.fees, booking.bookingProofs,
 * invoice.tickets.
 *
 * ── Vòng đời hóa đơn ────────────────────────────────────────
 * DRAFT → ISSUED : xóa draftFile trên đĩa + set draftFile=null
 * ISSUED → ADJUSTED : GIỮ issuedFile, thêm adjustmentFile + adjustmentRecordFile
 */
@Service
@RequiredArgsConstructor
@Log4j2
public class BookingService {

    private static final Set<String> KINDS      = Set.of("NEW", "EXCHANGE", "REFUND", "SERVICE");
    private static final Set<String> CURRENCIES = Set.of("USD", "VND");
    private static final Set<String> PAID       = Set.of("PENDING", "PAID");
    private static final Set<String> INV_STATUS = Set.of("DRAFT", "ISSUED", "ADJUSTED");

    private final BookingRepository     bookingRepo;
    private final TicketRepository      ticketRepo;
    private final TicketFileRepository  ticketFileRepo;
    private final InvoiceRepository     invoiceRepo;
    private final CompanyRepository     companyRepo;
    private final PaymentService        paymentService;
    private final VmbStorageService     storage;
    // 2026-11-16: Tự động hạch toán công nợ HNH / ký quỹ VJ khi xuất vé.
    private final FinanceService        financeService;
    // 2026-12-08: đảo tiền khách đã thu khi hãng hoàn vé.
    private final BookingPaymentRepository paymentRepo;
    // 2026-12-09: tạo nhắc việc làm biên bản khi đánh dấu hãng hoàn vé.
    private final TodoTaskService       todoTaskService;

    // ── LIST & GET ─────────────────────────────────────────────

    @Transactional(readOnly = true)
    public Page<Booking> list(String q, Long fromSale, Long toSale, String paymentStatus,
                              int page, int size) {
        return list(q, fromSale, toSale, paymentStatus, page, size, false);
    }

    /**
     * ── 2026-11-17: Chế độ compact cho tab Customers ───────────────────────
     * compact=true → hydrate NHẸ (chỉ segments, tickets, fees, invoices,
     * invoice.tickets), BỎ QUA ticketFiles + bookingProofs (không cần cho
     * tổng hợp theo công ty). Giảm số query lazy-load và payload.
     */
    @Transactional(readOnly = true)
    public Page<Booking> list(String q, Long fromSale, Long toSale, String paymentStatus,
                              int page, int size, boolean compact) {
        Page<Booking> paged = bookingRepo.search(
                (q != null && !q.isBlank()) ? q.trim() : null,
                fromSale, toSale,
                (paymentStatus != null && !paymentStatus.isBlank()) ? paymentStatus.trim() : null,
                // 2026-11-17: Nâng trần size 200 → 2000 để tab Customers lấy
                //   toàn bộ booking trong 1 request (tránh gọi 3 lần phân trang).
                PageRequest.of(page, Math.min(Math.max(size, 1), 2000)));
        for (Booking b : paged.getContent()) {
            if (compact) hydrateCompact(b); else hydrate(b);
        }
        return paged;
    }

    /**
     * Tính totals. Sau refactor: tổng "phí dịch vụ" = sum của TICKET FEES
     * (thay vì cột serviceFee cũ đã bỏ).
     */
    @Transactional(readOnly = true)
    public java.util.List<BookingTotals> totals(String q, Long fromSale, Long toSale, String paymentStatus) {
        var all = bookingRepo.searchAll(
                (q != null && !q.isBlank()) ? q.trim() : null, fromSale, toSale,
                (paymentStatus != null && !paymentStatus.isBlank()) ? paymentStatus.trim() : null);

        java.util.Map<String, double[]> acc = new java.util.LinkedHashMap<>();
        java.util.Map<String, Integer> counts = new java.util.HashMap<>();

        for (Booking b : all) {
            // Trigger fees fetch (BatchSize=50) — quan trọng cho totals!
            for (Ticket t : b.getTickets()) t.getFees().size();

            // 2026-10-12: Split theo currency CẤP FEE, không chỉ booking.currency.
            //   - basePrice/collectionFee/issuanceFee: luôn ở booking.currency.
            //   - mỗi TicketFee: fee.currency (hoặc null → booking.currency).
            // → 1 booking USD có fee VND sẽ cộng VND fee vào bucket VND.
            String bookingCur = b.getCurrency() == null ? "VND" : b.getCurrency();
            double[] sb = acc.computeIfAbsent(bookingCur, k -> new double[5]);
            int cnt = counts.getOrDefault(bookingCur, 0);
            double rateB = parse(b.getExchangeRate());
            for (Ticket t : b.getTickets()) {
                // 2026-12-09: Vé đã hủy KHÔNG tính vào tổng (hủy lẻ: vé còn lại vẫn tính).
                if (tkRefunded(t, b)) continue;
                double base = parse(t.getBasePrice());
                double coll = parse(t.getCollectionFee());
                double iss  = parse(t.getIssuanceFee());
                // 2026-11-07: hnh_fee luôn VND → quy đổi về bookingCur để cộng chung bucket basePrice.
                double hnhRaw = parse(t.getHnhFee());
                double hnh = hnhRaw;
                if (hnhRaw != 0 && "USD".equalsIgnoreCase(bookingCur) && rateB > 0) {
                    hnh = hnhRaw / rateB;
                }
                // HNH cộng chung vào basePrice-bucket (giá bán đối với HNH).
                base += hnh;
                // 3 cột gốc gộp vào bucket của booking.currency.
                sb[0] += base + coll;
                sb[3] += iss;
                double tiBase = base + coll + iss;
                sb[2] += base + coll;   // withCollection, placeholder cộng svc riêng dưới
                sb[4] += tiBase;        // grandTotal, cộng svc riêng dưới
                // Fees: cộng vào bucket theo fee.currency riêng.
                for (TicketFee f : t.getFees()) {
                    double amt = parse(f.getAmount());
                    String fcur = f.getCurrency();
                    if (fcur == null || fcur.isBlank()) fcur = bookingCur;
                    double[] bucket = acc.computeIfAbsent(fcur, k -> new double[5]);
                    bucket[1] += amt;        // serviceFee
                    bucket[2] += amt;        // subTotal
                    bucket[4] += amt;        // grandTotal
                }
                cnt++;
            }
            counts.put(bookingCur, cnt);
        }

        for (String cur : new String[]{"VND", "USD"}) acc.computeIfAbsent(cur, k -> new double[5]);

        var out = new java.util.ArrayList<BookingTotals>();
        for (var e : acc.entrySet()) {
            String cur = e.getKey();
            double[] s = e.getValue();
            int digits = "USD".equals(cur) ? 2 : 0;
            out.add(BookingTotals.builder()
                    .currency(cur)
                    .withCollection(fmt(s[0], digits))
                    .serviceFee(fmt(s[1], digits))
                    .subTotal(fmt(s[2], digits))
                    .issuanceFee(fmt(s[3], digits))
                    .grandTotal(fmt(s[4], digits))
                    .ticketCount(counts.getOrDefault(cur, 0))
                    .build());
        }
        return out;
    }

    private static final java.util.Set<String> ALLOWED_FEE_CURRENCIES =
            java.util.Set.of("VND", "USD");

    private static double parse(String s) {
        if (s == null) return 0;
        String t = s.trim().replaceAll("\\s+", "");
        if (t.isEmpty()) return 0;

        // Bỏ ký tự lạ (chỉ giữ chữ số, dấu . , và dấu trừ)
        t = t.replaceAll("[^0-9.,\\-]", "");
        if (t.isEmpty() || t.equals("-")) return 0;

        int lastComma = t.lastIndexOf(',');
        int lastDot   = t.lastIndexOf('.');

        try {
            // Không có dấu phân cách nào → số nguyên
            if (lastComma < 0 && lastDot < 0) {
                return Double.parseDouble(t);
            }

            if (lastComma > lastDot) {
                // Dấu cuối là ','  →  xét phần sau nó
                String after = t.substring(lastComma + 1);
                if (!after.isEmpty() && after.length() <= 2) {
                    // "753,50" hoặc "1.672.381,50" → thập phân VN
                    return Double.parseDouble(t.replace(".", "").replace(",", "."));
                }
                // ',' là phân cách nghìn kiểu quốc tế "1,672,381"
                return Double.parseDouble(t.replace(",", ""));
            } else {
                // Dấu cuối là '.'  →  xét phần sau nó
                String after = t.substring(lastDot + 1);
                if (!after.isEmpty() && after.length() <= 2) {
                    long dotCount = t.chars().filter(c -> c == '.').count();
                    if (dotCount > 1) {
                        // "1.672.381" → nhiều dấu '.' = phân cách nghìn VN
                        return Double.parseDouble(t.replace(".", ""));
                    }
                    // "753.50" → thập phân quốc tế
                    return Double.parseDouble(t);
                }
                // '.' là phân cách nghìn VN "1.672.381"
                return Double.parseDouble(t.replace(".", ""));
            }
        } catch (NumberFormatException e) {
            log.warn("[VMB] parse money failed: '{}'", s);
            return 0;
        }
    }

    private static String fmt(double v, int digits) {
        java.math.BigDecimal bd = java.math.BigDecimal
                .valueOf(Math.abs(v))
                .setScale(digits, java.math.RoundingMode.HALF_UP);

        String plain = bd.toPlainString();     // "7469124"  |  "753.50"
        String[] parts = plain.split("\\.");
        String whole = parts[0];
        String frac  = parts.length > 1 ? parts[1] : "";

        // Chèn dấu '.' phân cách nghìn
        StringBuilder sb = new StringBuilder();
        int len = whole.length();
        for (int i = 0; i < len; i++) {
            if (i > 0 && (len - i) % 3 == 0) sb.append('.');
            sb.append(whole.charAt(i));
        }

        String body = frac.isEmpty() ? sb.toString() : sb + "," + frac;
        return v < 0 ? "-" + body : body;
    }

    @Transactional(readOnly = true)
    public Booking findFull(Long id) {
        var b = bookingRepo.findFullById(id);
        if (b == null) throw new ToolsException("Không tìm thấy booking.");
        hydrate(b);
        return b;
    }

    /**
     * ── 2026-10-16: Load các booking cùng invoice_group_id ──
     * Trả về list đã hydrate (bao gồm invoices + tickets) KHÁC chính booking b.
     * Dùng để map ra BookingIO với invoices gộp từ cả nhóm.
     */
    @Transactional(readOnly = true)
    public List<Booking> findLinkedBookings(Booking b) {
        // 2026-11-19: Link vé theo TỪNG VÉ (n vé → n link độc lập).
        //   Gộp 3 nguồn booking liên quan, dedup theo id, loại chính b:
        //     1. Sibling cũ theo invoice_group_id (tương thích dữ liệu cũ).
        //     2. Booking CHỦ mà các vé của b đang trỏ tới (ticket.linkedBookingId).
        //     3. Booking MEMBER có vé trỏ về b (b là chủ).
        if (b == null || b.getId() == null) return java.util.List.of();
        java.util.LinkedHashMap<Long, Booking> map = new java.util.LinkedHashMap<>();

        if (b.getInvoiceGroupId() != null) {
            for (Booking s : bookingRepo.findByInvoiceGroupId(b.getInvoiceGroupId())) {
                if (s != null && s.getId() != null && !s.getId().equals(b.getId()))
                    map.putIfAbsent(s.getId(), s);
            }
        }
        for (Ticket t : b.getTickets()) {
            Long mid = t.getLinkedBookingId();
            if (mid != null && !mid.equals(b.getId()) && !map.containsKey(mid)) {
                bookingRepo.findById(mid).ifPresent(m -> map.put(mid, m));
            }
        }
        for (Ticket t : ticketRepo.findByLinkedBookingId(b.getId())) {
            Booking m = t.getBooking();
            if (m != null && m.getId() != null && !m.getId().equals(b.getId()))
                map.putIfAbsent(m.getId(), m);
        }

        List<Booking> out = new ArrayList<>(map.values());
        for (Booking s : out) hydrate(s);
        return out;
    }

    /**
     * ── 2026-11-19: Link vé theo TỪNG VÉ ──
     * Resolve mã booking chủ của MỘT vé → id. Rỗng = không link (null).
     * Đánh dấu target là chủ (invoiceGroupId = chính nó) để tương thích logic cũ.
     */
    private boolean isMemberBooking(Booking x) {
        return x.getTickets() != null && x.getTickets().stream()
                .anyMatch(t -> t.getLinkedBookingId() != null
                        && !t.getLinkedBookingId().equals(x.getId()));
    }

    /**
     * Chọn booking CHỦ theo mã khi DB có nhiều booking trùng mã (cùng PNR phát
     * sinh nhiều đợt). Bỏ chính b và các booking đang là member; nếu còn nhiều
     * ứng viên hợp lệ thì chọn booking GẦN THỜI ĐIỂM TẠO (createdAt) của b nhất
     * — tức cùng đợt phát sinh — để ra đúng hóa đơn của đợt đó.
     */
    private Booking pickOwnerByCode(String code, Booking b, List<Booking> found) {
        List<Booking> cands = new ArrayList<>();
        for (Booking x : found) {
            if (b != null && b.getId() != null && x.getId().equals(b.getId())) continue;
            if (isMemberBooking(x)) continue;
            cands.add(x);
        }
        List<Booking> pool = cands.isEmpty() ? found : cands;
        if (pool.isEmpty()) return null;
        if (pool.size() == 1) return pool.get(0);

        long ref = (b != null && b.getCreatedAt() != null) ? b.getCreatedAt()
                : ((b != null && b.getUpdatedAt() != null) ? b.getUpdatedAt() : System.currentTimeMillis());
        Booking best = null;
        long bestDiff = Long.MAX_VALUE;
        for (Booking x : pool) {
            long xc = x.getCreatedAt() != null ? x.getCreatedAt() : 0L;
            long diff = Math.abs(xc - ref);
            if (diff < bestDiff) {
                bestDiff = diff;
                best = x;
            }
        }
        return best;
    }

    private Long resolveLinkTarget(String code, Booking b) {
        String c = code == null ? "" : code.trim();
        if (c.isEmpty()) return null;
        if (b.getBookingCode() != null && b.getBookingCode().equalsIgnoreCase(c))
            throw new ToolsException("Không thể link một vé với chính booking của nó.");
        var found = bookingRepo.findByBookingCodeIgnoreCase(c);
        if (found.isEmpty())
            throw new ToolsException("Không tìm thấy booking có mã: " + c);

        // ── 2026-11-25 (trùng mã KHÁC thời điểm) ─────────────────────────────
        //   DB có nhiều booking cùng booking_code vì cùng PNR phát sinh nhiều
        //   lần (mua mới / mua dịch vụ / đổi vé…) ở các thời điểm khác nhau →
        //   mỗi lần 1 hóa đơn. Loại ứng viên không thể làm chủ (chính b / đang
        //   là member), còn nhiều thì chọn booking chủ GẦN THỜI ĐIỂM TẠO của b
        //   NHẤT (cùng đợt phát sinh) thay vì báo lỗi.
        Booking target = pickOwnerByCode(c, b, found);
        if (target == null)
            throw new ToolsException("Không tìm thấy booking chủ hợp lệ cho mã: " + c);
        if (b.getId() != null && target.getId().equals(b.getId()))
            throw new ToolsException("Không thể link một vé với chính booking của nó.");

        // ── 2026-11-19 (fix bug 1): CHẶN link vòng / đảo vai trò ──
        //   (a) b đang là CHỦ (có vé booking khác trỏ về b) → không cho link đi,
        //       nếu không b vừa là chủ vừa là member → mất thông tin booking chủ.
        if (b.getId() != null && !ticketRepo.findByLinkedBookingId(b.getId()).isEmpty())
            throw new ToolsException(
                    "Booking \"" + b.getBookingCode() + "\" đang là booking CHỦ (có vé khác link vào). "
                            + "Hãy gỡ các vé đang link vào nó trước khi link booking này đi nơi khác.");
        //   (b) target đang là MEMBER (vé của target đã link đi booking khác) →
        //       không cho link vào một booking không phải chủ (tránh dây chuyền).
        boolean targetIsMember = target.getTickets() != null && target.getTickets().stream()
                .anyMatch(t -> t.getLinkedBookingId() != null
                        && !t.getLinkedBookingId().equals(target.getId()));
        if (targetIsMember)
            throw new ToolsException(
                    "Booking chủ \"" + c + "\" không hợp lệ: chính nó đang link sang booking khác. "
                            + "Chọn đúng booking CHỦ (booking sẽ xuất hóa đơn).");

        if (target.getInvoiceGroupId() == null) {
            target.setInvoiceGroupId(target.getId());
            bookingRepo.save(target);
        }
        return target.getId();
    }

    /**
     * Gán linkedBookingId cho vé theo mã chủ FE gửi kèm từng vé (TicketIO.linkedBookingCode).
     * Dùng chung cho create & update.
     */
    private void applyPerTicketLink(Ticket t, TicketIO in, Booking b) {
        t.setLinkedBookingId(resolveLinkTarget(in == null ? null : in.getLinkedBookingCode(), b));
        // 2026-11-20: Persist linkedTicketIds (CSV IDs vé của booking chủ dùng chung hoá đơn).
        //   - Vé không link → clear.
        //   - Vé có link nhưng không chọn vé cụ thể → null (= link toàn bộ, backward compatible).
        //   - Vé có link + có chọn → CSV "123,456".
        if (t.getLinkedBookingId() == null) {
            t.setLinkedTicketIds(null);
        } else {
            t.setLinkedTicketIds(
                    vn.cungbay247.vmb.controller.VmbMapper.idsToCsv(
                            in == null ? null : in.getLinkedTicketIds()));
        }
    }

    /**
     * Tính lại marker invoice_group_id của b dựa trên các vé:
     *   - Có vé của booking khác trỏ về b   → b là CHỦ  (invoiceGroupId = b.id).
     *   - Mọi vé của b cùng trỏ 1 chủ duy nhất → b là MEMBER (invoiceGroupId = chủ).
     *   - Không link / nhiều chủ khác nhau   → null (dựa cross-invoice theo từng vé).
     */
    private void recomputeGroupMarker(Booking b) {
        if (b.getId() != null && !ticketRepo.findByLinkedBookingId(b.getId()).isEmpty()) {
            b.setInvoiceGroupId(b.getId());
            return;
        }
        Set<Long> masters = new HashSet<>();
        for (Ticket t : b.getTickets())
            if (t.getLinkedBookingId() != null) masters.add(t.getLinkedBookingId());
        b.setInvoiceGroupId(masters.size() == 1 ? masters.iterator().next() : null);
    }

    /**
     * Sau khi đã set linkedBookingId cho từng vé (trong applyTickets…), chốt lại
     * marker group cho b và các booking chủ liên quan, rồi tính lại trạng thái.
     */
    private void finalizeTicketLinks(Booking b, SaveBookingRequest req) {
        hydrate(b);
        // "Bỏ link tất cả": nếu b đang là chủ → gỡ toàn bộ member trỏ về b.
        if (Boolean.TRUE.equals(req.getClearInvoiceGroup())) {
            for (Ticket t : ticketRepo.findByLinkedBookingId(b.getId())) {
                t.setLinkedBookingId(null);
                ticketRepo.save(t);
            }
            for (Ticket t : b.getTickets()) t.setLinkedBookingId(null);
        }
        recomputeGroupMarker(b);
        bookingRepo.save(b);
        paymentService.recomputeStatus(b);
        // Tính lại marker + trạng thái cho các booking chủ mà vé của b trỏ tới.
        Set<Long> masters = new HashSet<>();
        for (Ticket t : b.getTickets())
            if (t.getLinkedBookingId() != null) masters.add(t.getLinkedBookingId());
        for (Long mid : masters) {
            bookingRepo.findById(mid).ifPresent(m -> {
                hydrate(m);
                recomputeGroupMarker(m);
                bookingRepo.save(m);
                paymentService.recomputeStatus(m);
            });
        }
    }

    /**
     * ── 2026-10-16 v2 ──
     * Trả về bookingCode của OWNER (nếu b là member). Null nếu b tự là owner
     * hoặc không trong group. owner = booking có id = b.invoiceGroupId.
     */
    /**
     * ── 2026-11-12 cross-booking cấp vé ─────────────────────────────
     * Invoice ở booking KHÁC nhưng có vé của booking b trong tập ticketIds.
     * Hydrate để mapper đọc được tickets và booking chủ.
     */
    @Transactional(readOnly = true)
    public List<Invoice> findCrossInvoices(Booking b) {
        if (b == null || b.getId() == null) return List.of();
        List<Invoice> invs = invoiceRepo.findCrossByBookingId(b.getId());
        for (Invoice inv : invs) {
            if (inv.getBooking() != null) hydrate(inv.getBooking());
            inv.getTickets().size();
        }
        return invs;
    }

    /**
     * ── 2026-11-17: Batch cross-invoice cho NHIỀU booking (chống N+1) ───────
     * Dùng cho endpoint list: thay vì gọi {@link #findCrossInvoices} từng
     * booking (mỗi lần 1 query), chạy 1 query gom hết rồi trả về
     * Map&lt;bookingId, List&lt;Invoice&gt;&gt;. Mỗi invoice chỉ hydrate 1 lần.
     */
    @Transactional(readOnly = true)
    public java.util.Map<Long, List<Invoice>> findCrossInvoicesBatch(java.util.Collection<Long> bookingIds) {
        java.util.Map<Long, List<Invoice>> out = new java.util.HashMap<>();
        if (bookingIds == null || bookingIds.isEmpty()) return out;

        List<Object[]> rows = invoiceRepo.findCrossByBookingIds(bookingIds);
        java.util.Set<Long> hydratedInv = new java.util.HashSet<>();
        for (Object[] row : rows) {
            Long bid = (Long) row[0];
            Invoice inv = (Invoice) row[1];
            // Hydrate mỗi invoice đúng 1 lần (tickets + booking chủ).
            if (inv.getId() != null && hydratedInv.add(inv.getId())) {
                if (inv.getBooking() != null) hydrate(inv.getBooking());
                inv.getTickets().size();
            }
            out.computeIfAbsent(bid, k -> new java.util.ArrayList<>()).add(inv);
        }
        return out;
    }

    @Transactional(readOnly = true)
    public java.util.Map<Long, List<Invoice>> findCrossInvoicesBatchCompact(
            java.util.Collection<Long> bookingIds) {
        java.util.Map<Long, List<Invoice>> out = new java.util.HashMap<>();
        if (bookingIds == null || bookingIds.isEmpty()) return out;

        List<Object[]> rows = invoiceRepo.findCrossByBookingIds(bookingIds);
        java.util.Set<Long> touched = new java.util.HashSet<>();
        for (Object[] row : rows) {
            Long bid = (Long) row[0];
            Invoice inv = (Invoice) row[1];
            if (inv.getId() != null && touched.add(inv.getId())) {
                inv.getTickets().size();
                if (inv.getBooking() != null) inv.getBooking().getBookingCode();
            }
            out.computeIfAbsent(bid, k -> new java.util.ArrayList<>()).add(inv);
        }
        return out;
    }

    public String ownerCodeOf(Booking b, List<Booking> linked) {
        if (b == null || b.getInvoiceGroupId() == null) return null;
        if (b.getInvoiceGroupId().equals(b.getId())) return null; // self = owner
        for (Booking o : linked) {
            if (o != null && b.getInvoiceGroupId().equals(o.getId())) {
                return o.getBookingCode();
            }
        }
        return null;
    }

    /**
     * Trigger batch fetch. Cẩn thận thứ tự — đọc invoice.tickets phải sau khi
     * tickets đã được load.
     */
    private static void hydrate(Booking b) {
        b.getSegments().size();
        List<Ticket> tickets = b.getTickets();
        tickets.size();
        for (Ticket t : tickets) {
            t.getFees().size();
        }
        b.getTicketFiles().size();
        b.getBookingProofs().size();
        List<Invoice> invs = b.getInvoices();
        invs.size();
        // Trigger fetch join table cho từng invoice (batch)
        for (Invoice inv : invs) inv.getTickets().size();
    }

    /**
     * 2026-11-17: Hydrate NHẸ cho chế độ compact — KHÔNG đụng ticketFiles và
     * bookingProofs (tab Customers không cần). Giảm 2 batch-fetch + payload.
     */
    private static void hydrateCompact(Booking b) {
        b.getSegments().size();
        List<Ticket> tickets = b.getTickets();
        tickets.size();
        for (Ticket t : tickets) t.getFees().size();
        List<Invoice> invs = b.getInvoices();
        invs.size();
        for (Invoice inv : invs) inv.getTickets().size();
    }

    // ── CREATE / UPDATE ─────────────────────────────────────────

    @Transactional
    public Booking create(SaveBookingRequest req) {
        validateCommon(req);

        long now = System.currentTimeMillis();
        Booking b = Booking.builder()
                .kind(req.getKind())
                .airlineCode(nz(req.getAirlineCode()))
                .bookingCode(nz(req.getBookingCode()))
                .routeStr(nz(req.getRouteStr()))
                .currency(req.getCurrency())
                .exchangeRate(nz(req.getExchangeRate()))
                .note(nz(req.getNote()))
                .referrerName(nz(req.getReferrerName()))
                .saleDate(now)
                .sharedTicketFace(Boolean.TRUE.equals(req.getSharedTicketFace()))
                .refundedPaid(Boolean.FALSE)
                .createdAt(now)
                .updatedAt(now)
                .build();

        applySegments(b, req.getSegments());
        Ticket buyerTicket = applyTicketsForCreate(b, req.getTickets(), now);

        applyCostDefaults(b);   // 2026-11-17: điền giá vốn mặc định trước khi lưu
        Booking saved = bookingRepo.save(b);
        // 2026-11-20: vé người dùng chọn làm bên mua hóa đơn (sau save để có id).
        saved.setInvoiceBuyerTicketId(buyerTicket != null ? buyerTicket.getId() : null);
        // 2026-10-10: Tính status ngay sau khi tạo — booking total=0 → auto PAID.
        paymentService.recomputeStatus(saved);
        // 2026-10-16: Apply invoice group link nếu user yêu cầu khi tạo
        finalizeTicketLinks(saved, req);   // 2026-11-19: link vé theo từng vé
        // 2026-11-16: Hạch toán xuất vé (VJ → trừ ký quỹ, khác → tăng công nợ HNH).
        postTicketsFinance(saved);
        hydrate(saved);
        return saved;
    }

    @Transactional
    public Booking update(Long id, SaveBookingRequest req) {
        validateCommon(req);
        Booking b = bookingRepo.findFullById(id);
        if (b == null) throw new ToolsException("Không tìm thấy booking.");

        boolean oldShared = b.isSharedFace();
        boolean newShared = Boolean.TRUE.equals(req.getSharedTicketFace());

        b.setKind(req.getKind());
        b.setAirlineCode(nz(req.getAirlineCode()));
        b.setBookingCode(nz(req.getBookingCode()));
        b.setRouteStr(nz(req.getRouteStr()));
        b.setCurrency(req.getCurrency());
        b.setExchangeRate(nz(req.getExchangeRate()));
        b.setNote(nz(req.getNote()));
        b.setReferrerName(nz(req.getReferrerName()));
        b.setSharedTicketFace(newShared);
        b.setUpdatedAt(System.currentTimeMillis());

        b.getSegments().clear();
        applySegments(b, req.getSegments());

        Ticket buyerTicket = applyTicketsForUpdate(b, req.getTickets());

        if (oldShared != newShared) cleanupFacesOnScopeChange(b, newShared);

        applyCostDefaults(b);   // 2026-11-17: điền giá vốn mặc định cho vé chưa nhập

        // 2026-11-20: vé người dùng chọn làm bên mua hóa đơn. Flush để vé MỚI có
        //   id trước khi tham chiếu; vé bị xóa thì chosen=null → về auto.
        if (buyerTicket != null && buyerTicket.getId() == null) bookingRepo.saveAndFlush(b);
        b.setInvoiceBuyerTicketId(buyerTicket != null ? buyerTicket.getId() : null);

        paymentService.recomputeStatus(b);

        // 2026-10-16: Apply invoice group link (có thể link mới hoặc bỏ link).
        finalizeTicketLinks(b, req);   // 2026-11-19: link vé theo từng vé

        // 2026-11-16: Hạch toán xuất vé cho các vé mới (idempotent theo ticketId).
        postTicketsFinance(b);

        hydrate(b);
        return b;
    }

    /**
     * ── 2026-10-16: Xử lý link/unlink invoice group ──
     *
     * clearInvoiceGroup=TRUE   → gỡ b khỏi group hiện tại. Nếu sau khi gỡ chỉ
     *                             còn 1 booking → group chỉ 1 member là vô
     *                             nghĩa, clear luôn group của member còn lại.
     *
     * linkedBookingCode có giá trị:
     *   - Tìm booking "target" theo mã.
     *   - Nếu target có group → b.group = target.group.
     *   - Nếu target không có group → tạo group mới (max+1), gán cho cả b và
     *     target.
     *   - Nếu không tìm thấy → ném ToolsException.
     *
     * Cả 2 field null/empty → giữ nguyên.
     */
    /**
     * ── 2026-10-16 v2: Owner model + mirror sync ──
     *
     * Model: owner booking có invoice_group_id = chính nó (self-pointer).
     *        Member booking có invoice_group_id = owner.id.
     *        Owner luôn là booking được "link ĐẾN" (user nhập mã của nó
     *        vào field linkedBookingCode của booking khác).
     *
     * Khi link mới:
     *   - target → trở thành (hoặc đã là) owner. target.invoice_group_id = target.id.
     *   - b (requester) → thành member. b.invoice_group_id = target.id.
     *   - Sync mirror invoices từ owner → b (duplicate các invoice của owner).
     *
     * Khi clear:
     *   - Xóa tất cả mirror invoices của b.
     *   - Set b.invoice_group_id = null.
     *   - Nếu owner chỉ còn 1 member (chính nó) → clear owner (set null).
     */
    /**
     * ── 2026-11-12 Link vé qua booking chủ ─────────────────────────
     *
     * UX: Ở booking phụ (b), user nhập mã chủ + tick các HÀNH KHÁCH (ticket)
     *     muốn link sang chủ. Sau khi lưu:
     *   · Với mỗi ticketId: t.linkedBookingId = target.id
     *   · b.invoice_group_id = target.id (nếu còn ≥1 ticket được link)
     *   · target.invoice_group_id = target.id (self-pointer, promote owner)
     *
     * Chủ upload hóa đơn → picker hiện cả vé linked từ bên ngoài, invoice
     * cover cross-booking tickets. Booking phụ thấy hóa đơn đó qua
     * findCrossByBookingId. Không có khái niệm "transfer invoice".
     *
     * clearInvoiceGroup = true → clear linkedBookingId của tất cả vé b đã
     *     link sang owner hiện tại, clear b.invoice_group_id.
     */
    private void applyInvoiceGroupLink(Booking b, SaveBookingRequest req) {
        boolean doClear = Boolean.TRUE.equals(req.getClearInvoiceGroup());
        String targetCode = req.getLinkedBookingCode() == null
                ? "" : req.getLinkedBookingCode().trim();
        List<Long> linkTicketIds = req.getLinkedTicketIds();

        if (doClear) {
            Long oldGroup = b.getInvoiceGroupId();
            boolean wasOwner = oldGroup != null && oldGroup.equals(b.getId());
            if (wasOwner) {
                // Clear tất cả members
                var members = bookingRepo.findByInvoiceGroupId(oldGroup);
                for (Booking m : members) {
                    if (m.getId().equals(b.getId())) continue;
                    for (Ticket t : m.getTickets()) {
                        if (t.getLinkedBookingId() != null && t.getLinkedBookingId().equals(b.getId())) {
                            t.setLinkedBookingId(null);
                        }
                    }
                    m.setInvoiceGroupId(null);
                    bookingRepo.save(m);
                    paymentService.recomputeStatus(m);
                }
            } else {
                // Clear tickets link của chính b
                hydrate(b);
                for (Ticket t : b.getTickets()) {
                    if (t.getLinkedBookingId() != null && t.getLinkedBookingId().equals(oldGroup)) {
                        t.setLinkedBookingId(null);
                    }
                }
            }
            if (b.getInvoiceGroupId() != null) deleteMirrorInvoicesOf(b);
            b.setInvoiceGroupId(null);
            bookingRepo.save(b);
            paymentService.recomputeStatus(b);
            return;
        }

        if (targetCode.isEmpty()) return;

        if (b.getBookingCode() != null && b.getBookingCode().equalsIgnoreCase(targetCode)) {
            throw new ToolsException("Không thể link một booking với chính nó.");
        }

        var found = bookingRepo.findByBookingCodeIgnoreCase(targetCode);
        if (found.isEmpty()) {
            throw new ToolsException("Không tìm thấy booking có mã: " + targetCode);
        }
        // 2026-11-25: trùng mã khác thời điểm → chọn chủ gần thời điểm tạo của b nhất.
        Booking target = pickOwnerByCode(targetCode, b, found);
        if (target == null) {
            throw new ToolsException("Không tìm thấy booking chủ hợp lệ cho mã: " + targetCode);
        }
        if (target.getId().equals(b.getId())) {
            throw new ToolsException("Không thể link một booking với chính nó.");
        }
        if (target.getInvoiceGroupId() != null && !target.getInvoiceGroupId().equals(target.getId())) {
            throw new ToolsException("Booking " + target.getBookingCode()
                    + " đang link vào booking khác — không thể làm chủ.");
        }

        if (b.getInvoiceGroupId() != null && b.getInvoiceGroupId().equals(b.getId())) {
            var myMembers = bookingRepo.findByInvoiceGroupId(b.getId());
            boolean hasOtherMember = myMembers.stream().anyMatch(m -> !m.getId().equals(b.getId()));
            if (hasOtherMember) {
                throw new ToolsException("Booking này đang làm chủ cho booking khác — "
                        + "bỏ link các booking đó trước rồi mới link sang chủ mới.");
            }
        }

        if (b.getInvoiceGroupId() != null && !b.getInvoiceGroupId().equals(target.getId())) {
            deleteMirrorInvoicesOf(b);
        }
        if (target.getInvoiceGroupId() == null) {
            target.setInvoiceGroupId(target.getId());
            bookingRepo.save(target);
        }
        b.setInvoiceGroupId(target.getId());

        // ── Link từng vé user đã tick (hoặc toàn bộ nếu rỗng = shortcut) ──
        hydrate(b);
        java.util.Set<Long> wanted = new java.util.HashSet<>();
        if (linkTicketIds != null && !linkTicketIds.isEmpty()) {
            wanted.addAll(linkTicketIds);
        } else {
            // Rỗng → link toàn bộ vé của b
            for (Ticket t : b.getTickets()) wanted.add(t.getId());
        }
        for (Ticket t : b.getTickets()) {
            if (wanted.contains(t.getId())) {
                t.setLinkedBookingId(target.getId());
            } else {
                // Vé không nằm trong danh sách này → nếu trước đó link đến chính
                // chủ này thì clear (user đổi lựa chọn).
                if (t.getLinkedBookingId() != null && t.getLinkedBookingId().equals(target.getId())) {
                    t.setLinkedBookingId(null);
                }
            }
        }

        bookingRepo.save(b);
        paymentService.recomputeStatus(b);
        paymentService.recomputeStatus(target);
    }

    /**
     * ── 2026-10-16 v2 helper: tạo bản sao Invoice (mirror) cho booking member ──
     * Mirror chia sẻ cùng stored file name (không duplicate file vật lý).
     * ticketIds của mirror luôn empty (= chung booking member) vì ticket của
     * owner không thuộc member.
     */
    private Invoice createMirrorInvoice(Invoice ownerInv, Booking member) {
        long now = System.currentTimeMillis();
        Invoice mirror = Invoice.builder()
                .booking(member)
                .sourceInvoiceId(ownerInv.getId())
                .status(ownerInv.getStatus())
                .note(ownerInv.getNote())
                .invoiceNumbers(ownerInv.getInvoiceNumbers())
                .draftFile(ownerInv.getDraftFile())
                .draftOriginal(ownerInv.getDraftOriginal())
                .issuedFile(ownerInv.getIssuedFile())
                .issuedOriginal(ownerInv.getIssuedOriginal())
                .adjustmentFile(ownerInv.getAdjustmentFile())
                .adjustmentOriginal(ownerInv.getAdjustmentOriginal())
                .adjustmentRecordFile(ownerInv.getAdjustmentRecordFile())
                .adjustmentRecordOriginal(ownerInv.getAdjustmentRecordOriginal())
                .createdAt(now)
                .updatedAt(now)
                .build();
        return invoiceRepo.save(mirror);
    }

    /**
     * Xóa tất cả mirror invoices thuộc 1 booking. KHÔNG xóa file vật lý vì
     * file được chia sẻ với owner (owner vẫn còn giữ reference).
     *
     * ── 2026-10-17 FIX ──
     * KHÔNG được dùng `m.setBooking(null)` + `invoiceRepo.delete(m)` kiểu như
     * `deleteInvoice()` làm — vì `booking_id` là NOT NULL, Hibernate flush sẽ
     * cố UPDATE trước (booking_id=null) rồi mới DELETE → vi phạm constraint,
     * rollback cả transaction (invoice_group_id bị quay về).
     *
     * Cách đúng: dùng orphanRemoval của Booking.invoices (cascade=ALL,
     * orphanRemoval=true). Chỉ cần `removeIf` khỏi collection + flush —
     * Hibernate tự sinh DELETE không update booking_id=null.
     */
    private void deleteMirrorInvoicesOf(Booking member) {
        if (member.getInvoices() == null || member.getInvoices().isEmpty()) {
            // Trường hợp collection chưa load: query & delete trực tiếp bằng
            // bookingRepo không được. Chuyển sang xóa thuần qua repository với
            // ID (JPA sẽ xóa trong 1 câu DELETE ... WHERE id IN (...) nếu
            // deleteAllById được tối ưu, hoặc 1 câu/row). Vì booking_id NOT
            // NULL, cách này KHÔNG set null — chỉ xóa.
            var mirrors = invoiceRepo.findMirrorsOfBooking(member.getId());
            if (!mirrors.isEmpty()) {
                invoiceRepo.deleteAllInBatch(mirrors);
            }
            invoiceRepo.flush();
            return;
        }
        // Collection đã load → dùng orphanRemoval để Hibernate biết đây là
        // xóa chủ động, không set FK null.
        boolean removed = member.getInvoices().removeIf(x -> x.getSourceInvoiceId() != null);
        if (removed) {
            // bookingRepo.save(member) để trigger cascade orphan removal
            bookingRepo.save(member);
            bookingRepo.flush();
        }
    }

    /**
     * ── 2026-10-16 v2: Propagate thay đổi owner invoice xuống mirrors ──
     * Gọi sau mọi mutation lên owner invoice (createInvoice, updateInvoice,
     * replaceInvoiceFile, deleteInvoiceFile).
     */
    void propagateOwnerInvoiceToMirrors(Invoice ownerInv) {
        if (ownerInv == null || ownerInv.getId() == null) return;
        if (ownerInv.getSourceInvoiceId() != null) return; // không phải owner, skip
        var mirrors = invoiceRepo.findBySourceInvoiceId(ownerInv.getId());
        long now = System.currentTimeMillis();
        for (Invoice m : mirrors) {
            m.setStatus(ownerInv.getStatus());
            m.setNote(ownerInv.getNote());
            m.setInvoiceNumbers(ownerInv.getInvoiceNumbers());
            m.setDraftFile(ownerInv.getDraftFile());
            m.setDraftOriginal(ownerInv.getDraftOriginal());
            m.setIssuedFile(ownerInv.getIssuedFile());
            m.setIssuedOriginal(ownerInv.getIssuedOriginal());
            m.setAdjustmentFile(ownerInv.getAdjustmentFile());
            m.setAdjustmentOriginal(ownerInv.getAdjustmentOriginal());
            m.setAdjustmentRecordFile(ownerInv.getAdjustmentRecordFile());
            m.setAdjustmentRecordOriginal(ownerInv.getAdjustmentRecordOriginal());
            m.setUpdatedAt(now);
        }
    }

    /**
     * Khi owner invoice bị xóa → xóa cả mirrors. File vật lý xóa 1 lần ở owner.
     *
     * 2026-10-17 FIX: cùng vấn đề booking_id NOT NULL — không setBooking(null).
     * Dùng deleteAllInBatch để Hibernate issue plain DELETE WHERE id IN (...).
     */
    /**
     * ── 2026-11-11: Gộp hóa đơn NHÁP vào hóa đơn vừa PHÁT HÀNH ──────────
     *
     * Khi tạo hóa đơn ISSUED/ADJUSTED, mọi hóa đơn nháp của cùng booking mà
     * trùng vé sẽ bị thay thế: phiếu thu (nếu có) chuyển sang hóa đơn mới,
     * file nháp bị xóa, bản nháp bị xóa.
     *
     * Vì sao cần: nhiều booking thu tiền TRƯỚC rồi mới phát hành hóa đơn.
     * Trước đây FE tự gọi deleteInvoice cho bản nháp, nhưng bản nháp đang giữ
     * phiếu thu nên DB chặn (khóa ngoại), lỗi bị nuốt ở FE → booking còn 2 hóa
     * đơn cho cùng tập vé, tổng phải thu nhân đôi, không bao giờ đủ tiền.
     *
     * Quy ước trùng vé (giống FE):
     *   - Bản nháp không gán vé nào  → là hóa đơn chung cả booking → trùng.
     *   - Hóa đơn mới không gán vé nào → cũng là chung cả booking → trùng hết.
     *   - Còn lại: trùng khi hai tập vé giao nhau.
     *
     * Hóa đơn nháp dạng "ké" từ booking khác (sourceInvoiceId != null) KHÔNG
     * đụng tới — chỉ booking gốc mới được quyết định.
     */
    private void absorbOverlappingDrafts(Booking b, Invoice issued) {
        Set<Long> newIds = new HashSet<>();
        if (issued.getTickets() != null) {
            for (Ticket t : issued.getTickets()) newIds.add(t.getId());
        }

        // ── 2026-11-12 cross-booking: quét DRAFT của MỌI booking đang
        //    đụng vào tập vé của hóa đơn mới. Trường hợp issued không gán vé
        //    (chung cả booking b) → chỉ xét DRAFT của chính b. ──
        List<Invoice> candidates = new ArrayList<>();
        if (newIds.isEmpty()) {
            for (Invoice d : new ArrayList<>(b.getInvoices())) candidates.add(d);
        } else {
            candidates.addAll(invoiceRepo.findByTicketIdIn(newIds));
            // bổ sung DRAFT "chung booking" (0 vé) của chính b — repo query
            // bên trên không bắt được vì nó dùng JOIN tickets.
            for (Invoice d : new ArrayList<>(b.getInvoices())) {
                if (!candidates.contains(d)) candidates.add(d);
            }
        }

        List<Invoice> victims = new ArrayList<>();
        for (Invoice d : candidates) {
            if (d.getId() == null || d.getId().equals(issued.getId())) continue;
            if (!"DRAFT".equals(d.getStatus())) continue;
            if (d.getSourceInvoiceId() != null) continue;      // legacy bản ké
            Set<Long> dIds = new HashSet<>();
            if (d.getTickets() != null) {
                for (Ticket t : d.getTickets()) dIds.add(t.getId());
            }
            // Chỉ nuốt DRAFT "chung booking" nếu nó thuộc đúng b và issued cũng chung.
            boolean overlap;
            if (dIds.isEmpty() && newIds.isEmpty()) {
                overlap = d.getBooking() != null && b.getId().equals(d.getBooking().getId());
            } else if (dIds.isEmpty()) {
                // DRAFT chung booking → chỉ coi là trùng nếu d thuộc đúng b.
                overlap = d.getBooking() != null && b.getId().equals(d.getBooking().getId());
            } else if (newIds.isEmpty()) {
                // issued chung booking b → chỉ nuốt draft có vé thuộc b.
                overlap = d.getTickets() != null && d.getTickets().stream()
                        .anyMatch(t -> t.getBooking() != null && b.getId().equals(t.getBooking().getId()));
            } else {
                overlap = dIds.stream().anyMatch(newIds::contains);
            }
            if (overlap) victims.add(d);
        }
        if (victims.isEmpty()) return;

        for (Invoice d : victims) {
            int moved = paymentService.transferPayments(d.getId(), issued);
            if (moved > 0) {
                log.info("[VMB][Invoice] Chuyển {} phiếu thu từ hóa đơn nháp #{} sang hóa đơn #{} (booking {})",
                        moved, d.getId(), issued.getId(), b.getBookingCode());
            }
            deleteMirrorsOfOwner(d.getId());
            deleteAllInvoiceFiles(d);
            Booking dBk = d.getBooking();
            if (dBk != null && dBk.getInvoices() != null) {
                dBk.getInvoices().remove(d);
            }
            d.setBooking(null);
            invoiceRepo.delete(d);
        }
        invoiceRepo.flush();
    }

    void deleteMirrorsOfOwner(Long ownerInvoiceId) {
        var mirrors = invoiceRepo.findBySourceInvoiceId(ownerInvoiceId);
        if (mirrors.isEmpty()) return;
        // Nếu bất kỳ mirror nào thuộc booking có collection đã load → gỡ ra
        // khỏi collection in-memory tránh orphan check.
        for (Invoice m : mirrors) {
            Booking mb = m.getBooking();
            if (mb != null && mb.getInvoices() != null) {
                mb.getInvoices().removeIf(x -> x.getId() != null && x.getId().equals(m.getId()));
            }
        }
        invoiceRepo.deleteAllInBatch(mirrors);
        invoiceRepo.flush();
    }

    private void cleanupFacesOnScopeChange(Booking b, boolean newShared) {
        var toRemove = new java.util.ArrayList<TicketFile>();
        for (TicketFile f : b.getTicketFiles()) {
            boolean isBookingLevel = (f.getTicket() == null);
            boolean keep = newShared ? isBookingLevel : !isBookingLevel;
            if (!keep) {
                storage.delete(f.getStoredName());
                toRemove.add(f);
            }
        }
        b.getTicketFiles().removeAll(toRemove);
    }

    @Transactional
    public void delete(Long id) {
        Booking b = bookingRepo.findFullById(id);
        if (b == null) return;
        hydrate(b);

        // 2026-11-16: Đảo ngược hạch toán công nợ/ký quỹ trước khi xóa vé.
        for (Ticket t : b.getTickets()) financeService.revertTicketIssue(t);

        for (TicketFile f : b.getTicketFiles()) storage.delete(f.getStoredName());
        for (BookingProof p : b.getBookingProofs()) storage.delete(p.getStoredName());
        for (Invoice inv : b.getInvoices()) deleteAllInvoiceFiles(inv);

        // 2026-10-16: Nếu booking này đang trong invoice group → check sau khi
        //   xóa còn lại bao nhiêu member. Chỉ 1 → clear luôn.
        Long gid = b.getInvoiceGroupId();
        bookingRepo.deleteById(id);
        if (gid != null) {
            var remaining = bookingRepo.findByInvoiceGroupId(gid);
            if (remaining.size() == 1) {
                remaining.get(0).setInvoiceGroupId(null);
                bookingRepo.save(remaining.get(0));
            }
        }
    }

    // ── MẶT VÉ (Ticket face) ────────────────────────────────────

    @Transactional
    public TicketFile uploadBookingFace(Long bookingId, MultipartFile file) {
        Booking b = bookingRepo.findById(bookingId)
                .orElseThrow(() -> new ToolsException("Không tìm thấy booking."));
        if (!b.isSharedFace()) {
            throw new ToolsException("Booking này đang ở chế độ mặt vé riêng — vui lòng bật 'mặt vé chung' trước.");
        }

        // 2026-12-02: giữ lại các mặt vé đã upload — một vé có thể gồm nhiều
        // trang (vé đi, vé về, phụ phí), trước đây upload file sau là mất file
        // trước. Muốn bỏ file nào thì xoá đích danh file đó.
        var stored = storage.store(file);
        TicketFile tf = TicketFile.builder()
                .booking(b)
                .ticket(null)
                .storedName(stored.storedName())
                .originalName(stored.originalName())
                .contentType(stored.contentType())
                .sizeBytes(stored.size())
                .createdAt(System.currentTimeMillis())
                .build();
        return ticketFileRepo.save(tf);
    }

    /** Xoá TẤT CẢ mặt vé chung của booking. */
    @Transactional
    public void deleteBookingFace(Long bookingId) {
        for (TicketFile f : ticketFileRepo.findBookingFace(bookingId)) {
            storage.delete(f.getStoredName());
            ticketFileRepo.delete(f);
        }
    }

    /** Xoá đúng một file mặt vé theo id — dùng khi một scope có nhiều file. */
    @Transactional
    public void deleteFaceFile(Long fileId) {
        var f = ticketFileRepo.findById(fileId).orElse(null);
        if (f == null) return;
        storage.delete(f.getStoredName());
        ticketFileRepo.delete(f);
    }

    @Transactional
    public TicketFile uploadTicketFace(Long ticketId, MultipartFile file) {
        Ticket t = ticketRepo.findById(ticketId)
                .orElseThrow(() -> new ToolsException("Không tìm thấy vé."));
        Booking b = t.getBooking();
        if (b.isSharedFace()) {
            throw new ToolsException("Booking này đang ở chế độ mặt vé chung — vui lòng tắt 'mặt vé chung' trước.");
        }

        var stored = storage.store(file);
        TicketFile tf = TicketFile.builder()
                .booking(b)
                .ticket(t)
                .storedName(stored.storedName())
                .originalName(stored.originalName())
                .contentType(stored.contentType())
                .sizeBytes(stored.size())
                .createdAt(System.currentTimeMillis())
                .build();
        return ticketFileRepo.save(tf);
    }

    /** Xoá TẤT CẢ mặt vé riêng của một vé. */
    @Transactional
    public void deleteTicketFace(Long ticketId) {
        for (TicketFile f : ticketFileRepo.findTicketFace(ticketId)) {
            storage.delete(f.getStoredName());
            ticketFileRepo.delete(f);
        }
    }

    // ── INVOICES ────────────────────────────────────────────────


    private void recomputeTicketOwnerBookings(java.util.Collection<Long> ticketBookingIds,
                                              java.util.Set<Long> skip) {
        for (Long bkId : ticketBookingIds) {
            if (bkId == null || skip.contains(bkId)) continue;
            skip.add(bkId);
            Booking full = bookingRepo.findFullById(bkId);
            if (full == null) continue;
            hydrate(full);
            paymentService.recomputeStatus(full);
            bookingRepo.save(full);
        }
    }

    /** Thu thập bookingId sở hữu từng vé trong tập (vé có thể thuộc booking khác). */
    private java.util.Set<Long> ownerBookingIdsOfTickets(java.util.Collection<Ticket> tickets) {
        java.util.Set<Long> out = new java.util.LinkedHashSet<>();
        if (tickets == null) return out;
        for (Ticket t : tickets) {
            Booking tb = t.getBooking();
            if (tb != null && tb.getId() != null) out.add(tb.getId());
        }
        return out;
    }

    /**
     * @param ticketIds  Danh sách vé mà hóa đơn áp cho. Empty/null = chung cả booking.
     */
    @Transactional
    public Invoice createInvoice(Long bookingId, List<Long> ticketIds, String status, String note,
                                 String invoiceNumbers, Long issuedDate,
                                 MultipartFile draftFile,
                                 MultipartFile issuedFile,
                                 MultipartFile adjustmentFile,
                                 MultipartFile adjustmentRecordFile) {
        if (!INV_STATUS.contains(status)) throw new ToolsException("Trạng thái hóa đơn không hợp lệ.");
        // 2026-10-10: ISSUED/ADJUSTED yêu cầu nhập invoiceNumbers.
        if (("ISSUED".equals(status) || "ADJUSTED".equals(status))
                && (invoiceNumbers == null || invoiceNumbers.trim().isEmpty())) {
            throw new ToolsException("Hóa đơn đã phát hành phải nhập số hóa đơn.");
        }
        Booking b = bookingRepo.findById(bookingId)
                .orElseThrow(() -> new ToolsException("Không tìm thấy booking."));
        hydrate(b);

        // ── 2026-11-12: Nếu TẤT CẢ vé của booking đều được link sang chủ khác ──
        //   thì không cho tự upload (chỉ chủ upload). Nếu chỉ MỘT PHẦN vé bị
        //   link, booking vẫn được tạo hóa đơn cho các vé CÒN LẠI (chưa link).
        var localTickets = b.getTickets();
        if (localTickets != null && !localTickets.isEmpty()
                && localTickets.stream().allMatch(t -> t.getLinkedBookingId() != null
                && !t.getLinkedBookingId().equals(b.getId()))) {
            throw new ToolsException("Toàn bộ vé của booking đã link sang booking chủ — "
                    + "hóa đơn sẽ do chủ upload. Bỏ link trước nếu muốn upload riêng.");
        }

        // ── 2026-11-12 workflow: Chủ upload hóa đơn → tự động cover ──
        //   · vé riêng của chủ KHÔNG bị link ra ngoài
        //   · vé của member đã link sang chủ này (ticket.linkedBookingId = b.id)
        //   Nếu ticketIds rỗng (empty/null) và b có member link sang, auto-fill
        //   với cả vé chủ chưa-link + mọi vé linked. Không cần user tick tay.
        //
        //   Nếu b chỉ là booking standalone (không có member link) thì ticketIds
        //   rỗng vẫn mang nghĩa "chung cả booking" như cũ (cover vé b.getTickets()).
        if (ticketIds == null || ticketIds.isEmpty()) {
            boolean isOwner = b.getInvoiceGroupId() != null && b.getInvoiceGroupId().equals(b.getId());
            if (isOwner) {
                java.util.List<Long> autoIds = new java.util.ArrayList<>();
                for (Ticket t : localTickets) {
                    // Vé chủ chưa-link ra ngoài
                    if (t.getLinkedBookingId() == null || t.getLinkedBookingId().equals(b.getId())) {
                        autoIds.add(t.getId());
                    }
                }
                // Vé của member link sang chủ này
                var members = bookingRepo.findByInvoiceGroupId(b.getId());
                for (Booking m : members) {
                    if (m.getId().equals(b.getId())) continue;
                    hydrate(m);
                    for (Ticket mt : m.getTickets()) {
                        if (mt.getLinkedBookingId() != null && mt.getLinkedBookingId().equals(b.getId())) {
                            autoIds.add(mt.getId());
                        }
                    }
                }
                if (!autoIds.isEmpty()) {
                    ticketIds = autoIds;
                    log.info("[VMB][Invoice] Chủ {} auto-include {} vé (own + linked) vào hóa đơn mới",
                            b.getBookingCode(), autoIds.size());
                }
            }
        }

        // ── 2026-11-12 validate tập vé ──────────────────────────────────
        //   · Vé của CHÍNH b mà đã link ra ngoài → cấm (chủ mới được xuất).
        //   · Vé NGOÀI b (chủ gộp vé member) → phải đang link ĐÚNG về b, nếu
        //     không thì không được đính vào hóa đơn của b.
        if (ticketIds != null) {
            for (Long tid : ticketIds) {
                Ticket tk = localTickets == null ? null
                        : localTickets.stream().filter(x -> x.getId().equals(tid)).findFirst().orElse(null);
                if (tk != null) {
                    if (tk.getLinkedBookingId() != null && !tk.getLinkedBookingId().equals(b.getId())) {
                        throw new ToolsException("Vé #" + tid + " đã link sang booking "
                                + "chủ — chủ sẽ xuất hóa đơn cho vé này.");
                    }
                } else {
                    // Vé ngoài booking b: chỉ hợp lệ khi nó đang link về b.
                    Ticket foreign = ticketRepo.findById(tid).orElseThrow(() ->
                            new ToolsException("Vé #" + tid + " không tồn tại."));
                    if (foreign.getLinkedBookingId() == null
                            || !foreign.getLinkedBookingId().equals(b.getId())) {
                        throw new ToolsException("Vé #" + tid + " không link về booking này — "
                                + "không thể gộp vào hóa đơn.");
                    }
                }
            }
        }

        Set<Ticket> tickets = resolveTickets(b, ticketIds);

        long now = System.currentTimeMillis();
        Invoice inv = Invoice.builder()
                .booking(b)
                .tickets(tickets)
                .status(status)
                .note(nz(note))
                .invoiceNumbers(nz(invoiceNumbers))
                .issuedDate(issuedDate)
                .createdAt(now)
                .updatedAt(now)
                .build();

        applyInvoiceFiles(inv, status, draftFile, issuedFile, adjustmentFile, adjustmentRecordFile, true);

        Invoice saved = invoiceRepo.save(inv);
        // Đưa vào collection in-memory để recomputeStatus bên dưới nhìn thấy
        // hóa đơn vừa tạo (mappedBy nên không sinh thêm INSERT).
        if (!b.getInvoices().contains(saved)) b.getInvoices().add(saved);

        // ── 2026-11-11: Phát hành hóa đơn thì nuốt luôn bản nháp trùng vé ──
        if ("ISSUED".equals(status) || "ADJUSTED".equals(status)) {
            absorbOverlappingDrafts(b, saved);
        }

        // 2026-10-12: Khởi tạo paymentStatus/paidAmount + rollup lên booking.
        paymentService.recomputeInvoiceStatus(saved);
        paymentService.recomputeStatus(b);
        bookingRepo.save(b);

        // ── 2026-11-12: Hóa đơn của chủ có thể cover vé của booking member →
        //    recompute trạng thái các member đó (paymentStatus cache).
        java.util.Set<Long> recomputed = new java.util.HashSet<>();
        recomputed.add(b.getId());
        recomputeTicketOwnerBookings(ownerBookingIdsOfTickets(saved.getTickets()), recomputed);

        // ── 2026-11-12: KHÔNG tạo mirror invoice nữa. Mô hình mới dùng
        //    cross-booking tickets (invoice.tickets có thể chứa vé của
        //    booking khác). Logic mirror cũ giữ lại chỉ để migrate / dọn dẹp.
        return saved;
    }

    /**
     * Cho phép ĐỔI ticketIds khi update — user có thể chuyển hóa đơn từ "chung"
     * sang "riêng vé X" chẳng hạn. Nếu {@code newTicketIds} là null → không đổi.
     */
    @Transactional
    public Invoice updateInvoice(Long id, List<Long> newTicketIds, String newStatus, String note,
                                 String invoiceNumbers, Long issuedDate,
                                 MultipartFile draftFile,
                                 MultipartFile issuedFile,
                                 MultipartFile adjustmentFile,
                                 MultipartFile adjustmentRecordFile) {
        Invoice inv = invoiceRepo.findById(id)
                .orElseThrow(() -> new ToolsException("Không tìm thấy hóa đơn."));
        if (newStatus != null && !INV_STATUS.contains(newStatus))
            throw new ToolsException("Trạng thái hóa đơn không hợp lệ.");
        String target = newStatus != null ? newStatus : inv.getStatus();
        // 2026-10-10: ISSUED/ADJUSTED yêu cầu invoiceNumbers (của hiện tại hoặc mới).
        String effectiveNumbers = invoiceNumbers != null ? invoiceNumbers : inv.getInvoiceNumbers();
        if (("ISSUED".equals(target) || "ADJUSTED".equals(target))
                && (effectiveNumbers == null || effectiveNumbers.trim().isEmpty())) {
            throw new ToolsException("Hóa đơn đã phát hành phải nhập số hóa đơn.");
        }
        if (invoiceNumbers != null) inv.setInvoiceNumbers(nz(invoiceNumbers));

        if (newTicketIds != null) {
            Booking b = inv.getBooking();
            hydrate(b);
            Set<Ticket> tickets = resolveTickets(b, newTicketIds);
            inv.getTickets().clear();
            inv.getTickets().addAll(tickets);
        }

        applyInvoiceFiles(inv, target, draftFile, issuedFile, adjustmentFile, adjustmentRecordFile, false);

        if (!"DRAFT".equals(target) && inv.getDraftFile() != null) {
            storage.delete(inv.getDraftFile());
            inv.setDraftFile(null);
            inv.setDraftOriginal(null);
        }

        if (note != null) inv.setNote(nz(note));
        if (issuedDate != null) inv.setIssuedDate(issuedDate);   // 2026-11-16: ngày phát hành thực tế
        inv.setStatus(target);
        inv.setUpdatedAt(System.currentTimeMillis());
        // 2026-10-12: Scope ticket đổi → tổng thay đổi → cập nhật status.
        paymentService.recomputeInvoiceStatus(inv);
        Booking b = inv.getBooking();
        if (b != null) {
            paymentService.recomputeStatus(b);
            bookingRepo.save(b);
        }
        // 2026-10-16 v2: Propagate xuống mirrors (bỏ qua nếu đây là mirror).
        propagateOwnerInvoiceToMirrors(inv);
        return inv;
    }

    /**
     * Resolve list<Long> ticketIds trong booking. Empty/null → empty set (chung
     * cả booking). Non-empty → validate mỗi id đều thuộc booking.
     */
    /**
     * ── 2026-11-12 cross-booking cấp vé ─────────────────────────────
     * Trước đây ticket PHẢI thuộc booking b; nay cho phép link vé của booking
     * khác (invoice vẫn thuộc b nhưng cover thêm vé bên ngoài). Ticket
     * không tồn tại → vẫn báo lỗi.
     *
     * Khi kiểm tra "thuộc b" không còn, caller cần tự biết rằng đây là vé
     * cross — tiêu thụ ở mapper (gán sourceBookingId) và recompute status.
     */
    private Set<Ticket> resolveTickets(Booking b, List<Long> ticketIds) {
        Set<Ticket> tickets = new LinkedHashSet<>();
        if (ticketIds == null || ticketIds.isEmpty()) return tickets;
        Map<Long, Ticket> byId = new HashMap<>();
        for (Ticket t : b.getTickets()) byId.put(t.getId(), t);
        for (Long id : ticketIds) {
            Ticket t = byId.get(id);
            if (t == null) {
                // Vé ngoài booking — fetch từ repo. Không tìm thấy → lỗi.
                t = ticketRepo.findById(id).orElseThrow(() ->
                        new ToolsException("Vé #" + id + " không tồn tại."));
            }
            tickets.add(t);
        }
        return tickets;
    }

    @Transactional
    public void deleteInvoice(Long id) {
        Invoice inv = invoiceRepo.findById(id)
                .orElseThrow(() -> new ToolsException("Không tìm thấy hóa đơn."));
        // 2026-10-16 v2: Mirror không được xóa trực tiếp — chỉ owner mới
        //   quyết. Nếu caller gọi delete trên mirror → chuyển hướng lên owner.
        if (inv.getSourceInvoiceId() != null) {
            throw new ToolsException("Hóa đơn này được chia sẻ từ booking khác — vui lòng xóa ở booking gốc.");
        }
        // 2026-11-12: Thu thập booking sở hữu vé TRƯỚC khi xóa (hóa đơn của chủ
        //   có thể cover vé member) để recompute lại trạng thái các member sau.
        java.util.Set<Long> affectedBookingIds = ownerBookingIdsOfTickets(inv.getTickets());

        // Nếu là owner → xóa mirrors TRƯỚC (chúng share file name với owner,
        //   nhưng không xóa storage riêng; owner xóa 1 lần ở dưới).
        deleteMirrorsOfOwner(inv.getId());
        Booking b = inv.getBooking();
        deleteAllInvoiceFiles(inv);

        // ── 2026-10-13 FIX quan trọng ────────────────────────
        // Trước đây: invoiceRepo.delete(inv) → sau đó recomputeStatus(b)
        // sẽ iterate b.getInvoices() (collection in-memory, VẪN CHỨA inv),
        // gọi recomputeInvoiceStatus(inv) + invoiceRepo.save(inv) → Hibernate
        // RESURRECT invoice đã delete (upsert ngược). User tưởng "xóa không
        // chạy" nhưng thực ra xóa xong lại tự insert lại ngay trong cùng tx.
        //
        // Fix:
        //  1) Remove inv khỏi collection b.getInvoices() TRƯỚC khi delete,
        //     để recomputeStatus không nhìn thấy nó nữa.
        //  2) Flush delete ngay bằng invoiceRepo.flush() để đảm bảo DB xóa
        //     trước khi recompute đọc lại trạng thái.
        //  3) Tách rời khỏi parent reference để tránh orphan check.
        if (b != null) {
            b.getInvoices().remove(inv);
        }
        inv.setBooking(null);
        invoiceRepo.delete(inv);
        invoiceRepo.flush();

        java.util.Set<Long> recomputed = new java.util.HashSet<>();
        if (b != null) {
            paymentService.recomputeStatus(b);
            bookingRepo.save(b);
            recomputed.add(b.getId());
        }
        // 2026-11-12: recompute các booking member có vé trên hóa đơn vừa xóa.
        recomputeTicketOwnerBookings(affectedBookingIds, recomputed);
    }

    @Transactional
    public Invoice replaceInvoiceFile(Long invoiceId, String slot, MultipartFile file) {
        Invoice inv = invoiceRepo.findById(invoiceId)
                .orElseThrow(() -> new ToolsException("Không tìm thấy hóa đơn."));
        if (file == null || file.isEmpty()) throw new ToolsException("Chưa chọn file.");
        var stored = storage.store(file);
        String oldName = null;
        switch (slot) {
            case "draft" -> {
                oldName = inv.getDraftFile();
                inv.setDraftFile(stored.storedName());
                inv.setDraftOriginal(stored.originalName());
            }
            case "issued" -> {
                oldName = inv.getIssuedFile();
                inv.setIssuedFile(stored.storedName());
                inv.setIssuedOriginal(stored.originalName());
            }
            case "adjustment" -> {
                oldName = inv.getAdjustmentFile();
                inv.setAdjustmentFile(stored.storedName());
                inv.setAdjustmentOriginal(stored.originalName());
            }
            case "record" -> {
                oldName = inv.getAdjustmentRecordFile();
                inv.setAdjustmentRecordFile(stored.storedName());
                inv.setAdjustmentRecordOriginal(stored.originalName());
            }
            default -> throw new ToolsException("Slot không hợp lệ (draft|issued|adjustment|record).");
        }
        if (oldName != null) storage.delete(oldName);
        inv.setUpdatedAt(System.currentTimeMillis());
        propagateOwnerInvoiceToMirrors(inv);
        return inv;
    }

    @Transactional
    public Invoice deleteInvoiceFile(Long invoiceId, String slot) {
        Invoice inv = invoiceRepo.findById(invoiceId)
                .orElseThrow(() -> new ToolsException("Không tìm thấy hóa đơn."));
        switch (slot) {
            case "draft" -> {
                if (inv.getDraftFile() != null) storage.delete(inv.getDraftFile());
                inv.setDraftFile(null);  inv.setDraftOriginal(null);
            }
            case "issued" -> {
                if (inv.getIssuedFile() != null) storage.delete(inv.getIssuedFile());
                inv.setIssuedFile(null); inv.setIssuedOriginal(null);
            }
            case "adjustment" -> {
                if (inv.getAdjustmentFile() != null) storage.delete(inv.getAdjustmentFile());
                inv.setAdjustmentFile(null); inv.setAdjustmentOriginal(null);
            }
            case "record" -> {
                if (inv.getAdjustmentRecordFile() != null) storage.delete(inv.getAdjustmentRecordFile());
                inv.setAdjustmentRecordFile(null); inv.setAdjustmentRecordOriginal(null);
            }
            default -> throw new ToolsException("Slot không hợp lệ (draft|issued|adjustment|record).");
        }
        inv.setUpdatedAt(System.currentTimeMillis());
        propagateOwnerInvoiceToMirrors(inv);
        return inv;
    }

    // ── TICKET STATUS ───────────────────────────────────────────

    @Transactional
    public Ticket setPaidStatus(Long ticketId, String status) {
        if (!PAID.contains(status)) throw new ToolsException("Trạng thái thanh toán không hợp lệ.");
        var t = ticketRepo.findById(ticketId)
                .orElseThrow(() -> new ToolsException("Không tìm thấy vé."));
        t.setPaidStatus(status);
        t.setUpdatedAt(System.currentTimeMillis());
        return t;
    }

    @Transactional
    public BookingIO setRefundedPaid(Long id, boolean refunded) {
        Booking b = bookingRepo.findById(id)
                .orElseThrow(() -> new ToolsException("Không tìm thấy booking."));
        if (!"REFUND".equals(b.getKind())) {
            throw new ToolsException("Chỉ booking Hoàn mới đánh dấu đã hoàn tiền.");
        }
        b.setRefundedPaid(refunded);
        b.setUpdatedAt(System.currentTimeMillis());
        bookingRepo.save(b);

        return refreshIO(id);
    }

    // ── 2026-12-08: HÃNG HOÀN / HỦY VÉ (khác kind=REFUND) ────────────────────

    /** Booking đã có hóa đơn PHÁT HÀNH (ISSUED/ADJUSTED) chưa. */
    private static boolean hasIssuedInvoice(Booking b) {
        if (b.getInvoices() == null) return false;
        return b.getInvoices().stream().anyMatch(inv ->
                "ISSUED".equals(inv.getStatus()) || "ADJUSTED".equals(inv.getStatus()));
    }

    private static final java.time.ZoneId VN_ZONE = java.time.ZoneId.of("Asia/Ho_Chi_Minh");

    /** saleDate (ms epoch) rơi đúng vào ngày hôm nay theo giờ VN. */
    private boolean isIssuedToday(Long saleDateMs) {
        if (saleDateMs == null) return false;
        java.time.LocalDate d = java.time.Instant.ofEpochMilli(saleDateMs).atZone(VN_ZONE).toLocalDate();
        return d.equals(java.time.LocalDate.now(VN_ZONE));
    }

    /**
     * Xử lý SỔ SÁCH khi "Hãng đã hoàn" cho MỘT TẬP VÉ bị hủy:
     *   on=true  → VJ cộng lại KÝ QUỸ / HNH giảm CÔNG NỢ (theo từng vé), VÀ trừ tiền
     *              khách khỏi quỹ theo tỷ trọng vé (nếu booking đã TT).
     *   on=false → đảo ngược.
     * Đây là nơi DUY NHẤT đụng tới sổ sách của luồng hủy vé.
     */
    private void applyRefundLedgerForTickets(Booking b, List<Ticket> tickets, boolean on, String note) {
        boolean paid = "PAID".equalsIgnoreCase(b.getPaymentStatus());
        for (Ticket t : tickets) {
            try {
                if (on) {
                    financeService.restoreAccountOnRefund(t, b.getAirlineCode(), note);
                    if (paid) financeService.reverseCustomerForTicket(t);
                } else {
                    financeService.revertAccountRestore(t, b.getAirlineCode());
                    financeService.restoreCustomerForTicket(t);
                }
            } catch (Exception e) {
                log.warn("[VMB] applyRefundLedger ticket {} lỗi: {}", t.getId(), e.getMessage());
            }
        }
    }

    // ── 2026-12-09: Trạng thái hủy HIỆU LỰC của 1 vé (ưu tiên cờ vé; fallback cờ
    //   booking legacy để dữ liệu hủy cũ ở cấp booking vẫn đúng). ──────────────
    private static boolean tkRefunded(Ticket t, Booking b) {
        if (t.getAirlineRefunded() != null) return Boolean.TRUE.equals(t.getAirlineRefunded());
        return Boolean.TRUE.equals(b.getAirlineRefunded());
    }
    private static boolean tkMoneyBack(Ticket t, Booking b) {
        if (t.getAirlineRefunded() != null) return Boolean.TRUE.equals(t.getRefundMoneyBack());
        return Boolean.TRUE.equals(b.getRefundMoneyBack());
    }
    private static boolean tkCustomerRefunded(Ticket t, Booking b) {
        if (t.getAirlineRefunded() != null) return Boolean.TRUE.equals(t.getCustomerRefunded());
        return Boolean.TRUE.equals(b.getCustomerRefunded());
    }

    /** Chọn vé để hủy: thuộc booking, nằm trong ticketIds (rỗng = TẤT CẢ), chưa hủy. */
    private List<Ticket> pickTicketsToCancel(Booking b, List<Long> ticketIds) {
        java.util.Set<Long> ids = (ticketIds == null) ? java.util.Set.of() : new java.util.HashSet<>(ticketIds);
        List<Ticket> out = new java.util.ArrayList<>();
        for (Ticket t : b.getTickets()) {
            if (!ids.isEmpty() && !ids.contains(t.getId())) continue;
            if (tkRefunded(t, b)) continue;    // đã hủy rồi → bỏ qua
            out.add(t);
        }
        return out;
    }

    /** Đồng bộ cờ TỔNG HỢP ở Booking (phục vụ totals/query cũ đọc entity). */
    private void syncBookingRefundFlags(Booking b) {
        List<Ticket> tks = b.getTickets();
        boolean all = !tks.isEmpty() && tks.stream().allMatch(t -> tkRefunded(t, b));
        b.setAirlineRefunded(all ? Boolean.TRUE : Boolean.FALSE);
        b.setRefundMoneyBack(all && tks.stream().allMatch(t -> tkMoneyBack(t, b)));
        b.setCustomerRefunded(all && tks.stream().allMatch(t -> tkCustomerRefunded(t, b)));
    }

    /** Tạo TODO nhắc làm biên bản (247Cungbay, +24h) khi có HĐ phát hành mà chưa có biên bản. */
    /** Lưu nhiều file (bỏ rỗng) → trả về list storedName. */
    private List<String> storeAll(List<MultipartFile> files) {
        List<String> names = new java.util.ArrayList<>();
        if (files != null) {
            for (MultipartFile f : files) {
                if (f != null && !f.isEmpty()) names.add(storage.store(f).storedName());
            }
        }
        return names;
    }

    /**
     * HỦY VÉ (hãng hoàn/hủy, vd delay). Chỉ đánh dấu đã hủy → loại khỏi công nợ/doanh thu/tổng/báo cáo.
     *   • Ghi chú tùy chọn. Biên bản KHÔNG upload ở đây — làm ở bước "Hãng đã hoàn".
     *   • Sổ sách CHƯA xử lý, trừ 1 ngoại lệ: vé HÃNG KHÁC VJ xuất & hủy CÙNG ngày hôm nay →
     *     "Hãng đã hoàn" tự bật ngay, giảm công nợ + trừ tiền khách (nếu đã TT) tức thì.
     *   • Các case còn lại (VJ, hoặc HNH khác ngày) → chờ bấm nút "Hãng đã hoàn".
     */
    @Transactional
    public BookingIO markAirlineRefund(Long id, List<Long> ticketIds, String refundNote) {
        Booking b = findFull(id);
        List<Ticket> targets = pickTicketsToCancel(b, ticketIds);
        if (targets.isEmpty()) {
            throw new ToolsException("Chọn ít nhất 1 vé để hủy.");
        }
        boolean isVj       = "VJ".equalsIgnoreCase(b.getAirlineCode());
        boolean sameDayHnh = !isVj && isIssuedToday(b.getSaleDate());
        long now = System.currentTimeMillis();

        for (Ticket t : targets) {
            t.setAirlineRefunded(Boolean.TRUE);
            t.setRefundMoneyBack(sameDayHnh);     // HNH cùng ngày → hãng-hoàn tự bật
            t.setCustomerRefunded(Boolean.FALSE);
            t.setRefundNote(nz(refundNote));
            t.setRefundedAt(now);
            t.setUpdatedAt(now);
        }
        b.setRefundNote(nz(refundNote));
        b.setRefundedAt(now);
        b.setUpdatedAt(now);
        syncBookingRefundFlags(b);
        bookingRepo.save(b);

        if (sameDayHnh) {
            applyRefundLedgerForTickets(b, targets, true,
                    "Cộng lại công nợ do hủy vé trong ngày · " + nz(b.getBookingCode()));
        }
        return refreshIO(id);
    }

    /**
     * "HÃNG ĐÃ HOÀN" — THAO TÁC 1 CHIỀU: chỉ bật được 1 lần, BẮT BUỘC upload biên bản (≥1,
     * nhiều file được). Đã bật thì KHÔNG sửa/thêm/bỏ. Xử lý sổ sách: VJ cộng ký quỹ /
     * HNH giảm công nợ + trừ tiền khách (nếu đã TT).
     */
    @Transactional
    public BookingIO setRefundMoneyBack(Long id, List<MultipartFile> records) {
        Booking b = findFull(id);
        // Áp cho các VÉ đã hủy nhưng CHƯA "hãng hoàn".
        List<Ticket> targets = b.getTickets().stream()
                .filter(t -> tkRefunded(t, b) && !tkMoneyBack(t, b)).toList();
        if (targets.isEmpty()) {
            boolean anyCancelled = b.getTickets().stream().anyMatch(t -> tkRefunded(t, b));
            throw new ToolsException(anyCancelled
                    ? "Đã đánh dấu hãng hoàn — không sửa lại được."
                    : "Booking chưa được đánh dấu hủy vé.");
        }
        List<String> stored = storeAll(records);
        if (stored.isEmpty()) {
            throw new ToolsException("Cần upload biên bản hãng hoàn.");
        }
        String csv = String.join(",", stored);
        long now = System.currentTimeMillis();
        for (Ticket t : targets) {
            t.setAirlineRefunded(Boolean.TRUE);   // chốt cờ cấp vé (kể cả vé legacy)
            t.setRefundRecordFiles(csv);
            t.setRefundMoneyBack(Boolean.TRUE);
            t.setUpdatedAt(now);
        }
        b.setUpdatedAt(now);
        syncBookingRefundFlags(b);
        bookingRepo.save(b);

        applyRefundLedgerForTickets(b, targets, true, "Hãng đã hoàn · " + nz(b.getBookingCode()));
        return refreshIO(id);
    }

    /**
     * "ĐÃ HOÀN KHÁCH" — THAO TÁC 1 CHIỀU: chỉ bật được 1 lần, BẮT BUỘC upload ảnh bằng chứng
     * chuyển khoản (≥1, nhiều file được). Đã bật thì KHÔNG sửa/thêm/bỏ. THUẦN đánh dấu —
     * KHÔNG đụng sổ sách (đã xử lý ở "Hãng đã hoàn"). Chỉ bật được sau "Hãng đã hoàn".
     */
    @Transactional
    public BookingIO setCustomerRefunded(Long id, List<MultipartFile> proofs) {
        Booking b = findFull(id);
        // Áp cho các VÉ đã "hãng hoàn" nhưng CHƯA "hoàn khách".
        List<Ticket> targets = b.getTickets().stream()
                .filter(t -> tkRefunded(t, b) && tkMoneyBack(t, b) && !tkCustomerRefunded(t, b)).toList();
        if (targets.isEmpty()) {
            boolean needMoneyBack = b.getTickets().stream().anyMatch(t -> tkRefunded(t, b) && !tkMoneyBack(t, b));
            if (needMoneyBack) {
                throw new ToolsException("Cần đánh dấu 'Hãng đã hoàn' trước khi hoàn khách.");
            }
            boolean anyCancelled = b.getTickets().stream().anyMatch(t -> tkRefunded(t, b));
            throw new ToolsException(anyCancelled
                    ? "Đã hoàn khách — không sửa lại được."
                    : "Booking chưa được đánh dấu hủy vé.");
        }
        List<String> stored = storeAll(proofs);
        if (stored.isEmpty()) {
            throw new ToolsException("Cần upload ảnh bằng chứng đã chuyển tiền cho khách.");
        }
        String csv = String.join(",", stored);
        long now = System.currentTimeMillis();
        for (Ticket t : targets) {
            t.setAirlineRefunded(Boolean.TRUE);
            t.setRefundProofFiles(csv);
            t.setCustomerRefunded(Boolean.TRUE);
            t.setUpdatedAt(now);
        }
        b.setUpdatedAt(now);
        syncBookingRefundFlags(b);
        bookingRepo.save(b);
        return refreshIO(id);
    }

    /** Dựng lại BookingIO đầy đủ (kèm linked/cross invoices + enrich công ty). */
    private BookingIO refreshIO(Long id) {
        Booking full = findFull(id);
        var linked = findLinkedBookings(full);
        var cross = findCrossInvoices(full);
        BookingIO io = vn.cungbay247.vmb.controller.VmbMapper.toBookingIO(
                full, linked, ownerCodeOf(full, linked), cross);
        enrichCompanies(List.of(io));
        return io;
    }

    // ═══════════════════════════════════════════════════════════════
    //  PRIVATE HELPERS
    // ═══════════════════════════════════════════════════════════════

    private static String nz(String s) { return s == null ? "" : s.trim(); }

    private static void validateCommon(SaveBookingRequest req) {
        if (req == null) throw new ToolsException("Thiếu dữ liệu.");
        if (!KINDS.contains(req.getKind())) throw new ToolsException("Loại giao dịch không hợp lệ.");
        if (!CURRENCIES.contains(req.getCurrency())) throw new ToolsException("Đồng tiền không hợp lệ.");
        if ("USD".equals(req.getCurrency())) {
            if (req.getExchangeRate() == null || req.getExchangeRate().isBlank()) {
                throw new ToolsException("Vé USD cần nhập tỷ giá 1 USD = ? VND.");
            }
        }
        if (req.getTickets() == null || req.getTickets().isEmpty())
            throw new ToolsException("Cần ít nhất 1 vé.");
    }

    private static void applySegments(Booking b, List<SegmentIO> segs) {
        if (segs == null) return;
        int i = 0;
        for (SegmentIO s : segs) {
            if (s.getFromCode() == null || s.getFromCode().length() != 3
                    || s.getToCode()   == null || s.getToCode().length()   != 3) {
                throw new ToolsException("Mã sân bay phải 3 ký tự (IATA).");
            }
            b.addSegment(BookingSegment.builder()
                    .fromCode(s.getFromCode().toUpperCase(Locale.ROOT))
                    .toCode(s.getToCode().toUpperCase(Locale.ROOT))
                    .departLocalMs(s.getDepartLocalMs())
                    .segOrder(i++)
                    .build());
        }
    }

    /** @return vé được NGƯỜI DÙNG chọn làm bên mua hóa đơn (hoặc null). */
    private Ticket applyTicketsForCreate(Booking b, List<TicketIO> ins, long now) {
        Ticket chosen = null;
        for (TicketIO in : ins) {
            Ticket t = newTicket(in, now);
            applyPerTicketLink(t, in, b);   // 2026-11-19: link vé theo từng vé
            b.addTicket(t);
            if (Boolean.TRUE.equals(in.getInvoiceBuyer())) chosen = t;
        }
        return chosen;
    }

    /** @return vé được NGƯỜI DÙNG chọn làm bên mua hóa đơn (hoặc null). */
    private Ticket applyTicketsForUpdate(Booking b, List<TicketIO> ins) {
        long now = System.currentTimeMillis();
        Map<Long, Ticket> existing = new HashMap<>();
        for (Ticket t : b.getTickets()) if (t.getId() != null) existing.put(t.getId(), t);

        Set<Long> keepIds = new HashSet<>();
        List<Ticket> toAdd = new ArrayList<>();
        Ticket chosen = null;

        for (TicketIO in : ins) {
            if (in.getId() != null && existing.containsKey(in.getId())) {
                Ticket t = existing.get(in.getId());
                copyEditableFields(t, in);
                applyPerTicketLink(t, in, b);   // 2026-11-19: link vé theo từng vé
                t.setUpdatedAt(now);
                keepIds.add(in.getId());
                if (Boolean.TRUE.equals(in.getInvoiceBuyer())) chosen = t;
            } else {
                Ticket t = newTicket(in, now);
                applyPerTicketLink(t, in, b);   // 2026-11-19
                toAdd.add(t);
                if (Boolean.TRUE.equals(in.getInvoiceBuyer())) chosen = t;
            }
        }

        var ticketsToRemove = b.getTickets().stream()
                .filter(t -> t.getId() != null && !keepIds.contains(t.getId()))
                .toList();
        if (!ticketsToRemove.isEmpty()) {
            Set<Long> removedIds = new HashSet<>();
            for (Ticket t : ticketsToRemove) removedIds.add(t.getId());
            // Xóa mặt vé riêng
            var facesToRemove = b.getTicketFiles().stream()
                    .filter(f -> f.getTicket() != null && removedIds.contains(f.getTicket().getId()))
                    .toList();
            for (TicketFile f : facesToRemove) storage.delete(f.getStoredName());
            b.getTicketFiles().removeAll(facesToRemove);
            // Xóa proof file riêng
            var proofsToRemove = b.getBookingProofs().stream()
                    .filter(p -> p.getTicket() != null && removedIds.contains(p.getTicket().getId()))
                    .toList();
            for (BookingProof p : proofsToRemove) storage.delete(p.getStoredName());
            b.getBookingProofs().removeAll(proofsToRemove);
            // Xóa ticket ref trong invoices (many-to-many)
            for (Invoice inv : b.getInvoices()) {
                inv.getTickets().removeIf(t -> t.getId() != null && removedIds.contains(t.getId()));
            }
        }

        b.getTickets().removeIf(t -> t.getId() != null && !keepIds.contains(t.getId()));

        for (Ticket t : toAdd) b.addTicket(t);
        return chosen;
    }

    private static Ticket newTicket(TicketIO in, long now) {
        Ticket t = Ticket.builder()
                // 2026-11-08: Force viết HOA tên khách khi lưu ticket.
                .passengerName(nz(in.getPassengerName()).toUpperCase())
                .companyId(in.getCompanyId())
                .passengerId(in.getPassengerId())
                .passengerDocumentType(normalizeDocType(in.getPassengerDocumentType()))
                .ticketNumber(nz(in.getTicketNumber()))
                .basePrice(nz(in.getBasePrice()))
                .collectionFee(nz(in.getCollectionFee()))
                .issuanceFee(nz(in.getIssuanceFee()))
                .hnhFee(nz(in.getHnhFee()))
                .commission(validateCommissionPct(nz(in.getCommission())))             // 2026-11-16
                .commissionAmount(validateCommissionAmt(nz(in.getCommissionAmount()))) // 2026-11-16
                .costAmount(nz(in.getCostAmount()))                                     // 2026-11-17 (default tính sau)
                .paidStatus(PAID.contains(in.getPaidStatus()) ? in.getPaidStatus() : "PENDING")
                .note(nz(in.getNote()))
                .invoiceSplitNo(splitNo(in.getInvoiceSplitNo()))                        // 2026-12-03
                .createdAt(now)
                .updatedAt(now)
                .build();
        applyFees(t, in.getFees(), now);
        return t;
    }

    private static void copyEditableFields(Ticket t, TicketIO in) {
        // 2026-11-08: Force viết HOA tên khách khi lưu ticket.
        t.setPassengerName(nz(in.getPassengerName()).toUpperCase());
        t.setCompanyId(in.getCompanyId());
        t.setPassengerId(in.getPassengerId());
        t.setPassengerDocumentType(normalizeDocType(in.getPassengerDocumentType()));
        t.setTicketNumber(nz(in.getTicketNumber()));
        t.setBasePrice(nz(in.getBasePrice()));
        t.setCollectionFee(nz(in.getCollectionFee()));
        t.setIssuanceFee(nz(in.getIssuanceFee()));
        t.setHnhFee(nz(in.getHnhFee()));
        t.setCommission(validateCommissionPct(nz(in.getCommission())));             // 2026-11-16
        t.setCommissionAmount(validateCommissionAmt(nz(in.getCommissionAmount()))); // 2026-11-16
        t.setCostAmount(nz(in.getCostAmount()));                                     // 2026-11-17 (default tính sau)
        if (PAID.contains(in.getPaidStatus())) t.setPaidStatus(in.getPaidStatus());
        t.setNote(nz(in.getNote()));
        t.setInvoiceSplitNo(splitNo(in.getInvoiceSplitNo()));   // 2026-12-03
        mergeFees(t, in.getFees());
    }

    /**
     * Nhóm hóa đơn của vé. Số <= 0 hay null đều coi như chưa tách; BE không
     * đánh lại số liên tục — chỉ cần các vé cùng một hóa đơn mang cùng số.
     */
    private static Integer splitNo(Integer v) {
        return (v == null || v <= 0) ? null : v;
    }

    // ── 2026-11-16: Commission validators + finance posting ──────────

    /**
     * Hạch toán xuất vé cho mọi vé của booking (idempotent theo ticketId).
     * Vé VJ → trừ ký quỹ VJ; vé khác → tăng công nợ HNH.
     */
    private void postTicketsFinance(Booking b) {
        if (b == null || b.getTickets() == null) return;
        for (Ticket t : b.getTickets()) {
            try {
                financeService.postTicketIssue(t, b.getAirlineCode(), null);
            } catch (Exception e) {
                log.warn("[VMB] postTicketsFinance ticket {} lỗi: {}",
                        t.getId(), e.getMessage());
            }
        }
    }

    /**
     * % hoa hồng: chuỗi rỗng → null (clear); không rỗng phải parse ra 0 < x < 100.
     * Trả lại chuỗi đã trim/clean (dùng dấu chấm thập phân). Ném ToolsException khi vi phạm.
     */
    private static String validateCommissionPct(String s) {
        // 2026-11-17: để trống → mặc định "0".
        if (s == null || s.isBlank()) return "0";
        String t = s.trim().replace(',', '.');
        double n;
        try { n = Double.parseDouble(t); }
        catch (NumberFormatException e) { throw new ToolsException("Hoa hồng (%) không hợp lệ: " + s); }
        if (n == 0) return "0";
        if (!(n > 0 && n < 100)) throw new ToolsException("Hoa hồng (%) phải > 0 và < 100.");
        return t;
    }

    /**
     * Số tiền hoa hồng: chuỗi rỗng → null; không rỗng phải parse ra 1 <= x < 999999999.
     * Chấp nhận dạng VN "150.000" hoặc số thô "150000". Trả lại dạng VN (dấu chấm).
     */
    private static String validateCommissionAmt(String s) {
        // 2026-11-17: để trống → mặc định "0".
        if (s == null || s.isBlank()) return "0";
        String clean = s.trim().replace(".", "").replace(",", "");
        long n;
        try { n = Long.parseLong(clean); }
        catch (NumberFormatException e) { throw new ToolsException("Số tiền hoa hồng không hợp lệ: " + s); }
        if (n == 0) return "0";
        if (!(n >= 1 && n < 999_999_999L)) {
            throw new ToolsException("Số tiền hoa hồng phải >= 1 và < 999.999.999.");
        }
        return String.valueOf(n).replaceAll("\\B(?=(\\d{3})+(?!\\d))", ".");
    }

    /**
     * ── 2026-11-17: Tính giá vốn mặc định cho các vé chưa nhập ─────────────
     * costAmount rỗng → mặc định = (giá gốc + phí thu hộ + phí xuất vé) quy VNĐ
     * (nhân tỷ giá nếu booking là ngoại tệ). Vé user đã nhập giá vốn thì GIỮ.
     */
    private static void applyCostDefaults(Booking b) {
        if (b == null || b.getTickets() == null) return;
        boolean usd = b.getCurrency() != null && !"VND".equalsIgnoreCase(b.getCurrency());
        double rate = usd ? parse(b.getExchangeRate()) : 1;
        if (rate <= 0) rate = 1;
        for (Ticket t : b.getTickets()) {
            if (t.getCostAmount() == null || t.getCostAmount().isBlank()) {
                double cost = (parse(t.getBasePrice()) + parse(t.getCollectionFee())
                        + parse(t.getIssuanceFee())) * rate;
                t.setCostAmount(fmtVndInt(Math.round(cost)));
            }
        }
    }

    private static String fmtVndInt(long v) {
        return String.valueOf(v).replaceAll("\\B(?=(\\d{3})+(?!\\d))", ".");
    }

    /** "CCCD" | "PASSPORT" — khác → null. */
    private static String normalizeDocType(String s) {
        if (s == null) return null;
        String u = s.trim().toUpperCase(Locale.ROOT);
        return ("CCCD".equals(u) || "PASSPORT".equals(u)) ? u : null;
    }

    /** Ghi fees mới toàn bộ cho ticket vừa tạo (chưa có id nào). */
    private static void applyFees(Ticket t, List<TicketFeeIO> ins, long now) {
        if (ins == null) return;
        int idx = 0;
        for (TicketFeeIO in : ins) {
            if (!VmbFeeType.isValid(in.getFeeType())) {
                throw new ToolsException("Loại phí không hợp lệ: " + in.getFeeType());
            }
            t.addFee(TicketFee.builder()
                    .feeType(in.getFeeType())
                    .amount(nz(in.getAmount()))
                    .currency(normalizeFeeCurrency(in.getCurrency()))
                    .note(nz(in.getNote()))
                    .ticketNumber(nz(in.getTicketNumber()))
                    .vatRate(normalizeVatRate(in.getVatRate()))
                    .orderIdx(idx++)
                    .createdAt(now)
                    .build());
        }
    }

    /** 2026-10-12: null/blank/invalid → null (sẽ fall-back booking.currency ở tầng tính tổng). */
    /** Thuế suất VAT hợp lệ của dòng dịch vụ: 0 | 5 | 8 | 10. Null = mặc định 8%. */
    private static Integer normalizeVatRate(Integer v) {
        if (v == null) return null;
        if (v == 0 || v == 5 || v == 8 || v == 10) return v;
        throw new ToolsException("Thuế suất không hợp lệ: " + v + "% (chỉ 0, 5, 8, 10).");
    }

    private static String normalizeFeeCurrency(String c) {
        if (c == null) return null;
        String u = c.trim().toUpperCase(Locale.ROOT);
        if (u.isEmpty()) return null;
        return ALLOWED_FEE_CURRENCIES.contains(u) ? u : null;
    }

    /**
     * Merge fees khi update: nhận diện dòng cũ theo id, dòng mới không có id
     * là add. Dòng cũ không có trong request bị xóa. Cùng feeType lặp lại đều
     * xử lý được vì phân biệt theo id.
     */
    private static void mergeFees(Ticket t, List<TicketFeeIO> ins) {
        if (ins == null) ins = List.of();
        long now = System.currentTimeMillis();

        Map<Long, TicketFee> existing = new HashMap<>();
        for (TicketFee f : t.getFees()) if (f.getId() != null) existing.put(f.getId(), f);

        Set<Long> keepIds = new HashSet<>();
        List<TicketFee> toAdd = new ArrayList<>();

        int idx = 0;
        for (TicketFeeIO in : ins) {
            if (!VmbFeeType.isValid(in.getFeeType())) {
                throw new ToolsException("Loại phí không hợp lệ: " + in.getFeeType());
            }
            if (in.getId() != null && existing.containsKey(in.getId())) {
                TicketFee f = existing.get(in.getId());
                f.setFeeType(in.getFeeType());
                f.setAmount(nz(in.getAmount()));
                f.setCurrency(normalizeFeeCurrency(in.getCurrency()));
                f.setNote(nz(in.getNote()));
                f.setTicketNumber(nz(in.getTicketNumber()));
                f.setVatRate(normalizeVatRate(in.getVatRate()));
                f.setOrderIdx(idx);
                keepIds.add(in.getId());
            } else {
                toAdd.add(TicketFee.builder()
                        .feeType(in.getFeeType())
                        .amount(nz(in.getAmount()))
                        .currency(normalizeFeeCurrency(in.getCurrency()))
                        .note(nz(in.getNote()))
                        .ticketNumber(nz(in.getTicketNumber()))
                        .vatRate(normalizeVatRate(in.getVatRate()))
                        .orderIdx(idx)
                        .createdAt(now)
                        .build());
            }
            idx++;
        }

        t.getFees().removeIf(f -> f.getId() != null && !keepIds.contains(f.getId()));
        for (TicketFee f : toAdd) t.addFee(f);
    }

    private void applyInvoiceFiles(Invoice inv, String status,
                                   MultipartFile draftFile, MultipartFile issuedFile,
                                   MultipartFile adjustmentFile, MultipartFile adjustmentRecordFile,
                                   boolean isCreate) {
        if (draftFile != null && !draftFile.isEmpty()) {
            if (inv.getDraftFile() != null) storage.delete(inv.getDraftFile());
            var s = storage.store(draftFile);
            inv.setDraftFile(s.storedName());
            inv.setDraftOriginal(s.originalName());
        } else if (isCreate && "DRAFT".equals(status)) {
            throw new ToolsException("Cần chọn file hóa đơn nháp.");
        }

        if (issuedFile != null && !issuedFile.isEmpty()) {
            if (inv.getIssuedFile() != null) storage.delete(inv.getIssuedFile());
            var s = storage.store(issuedFile);
            inv.setIssuedFile(s.storedName());
            inv.setIssuedOriginal(s.originalName());
        } else if (isCreate && "ISSUED".equals(status)) {
            throw new ToolsException("Cần chọn file hóa đơn đã phát hành.");
        } else if (isCreate && "ADJUSTED".equals(status)) {
            throw new ToolsException("Cần chọn file hóa đơn đã phát hành trước khi điều chỉnh.");
        }

        if (adjustmentFile != null && !adjustmentFile.isEmpty()) {
            if (inv.getAdjustmentFile() != null) storage.delete(inv.getAdjustmentFile());
            var s = storage.store(adjustmentFile);
            inv.setAdjustmentFile(s.storedName());
            inv.setAdjustmentOriginal(s.originalName());
        } else if (isCreate && "ADJUSTED".equals(status)) {
            throw new ToolsException("Cần chọn file hóa đơn điều chỉnh.");
        }

        if (adjustmentRecordFile != null && !adjustmentRecordFile.isEmpty()) {
            if (inv.getAdjustmentRecordFile() != null) storage.delete(inv.getAdjustmentRecordFile());
            var s = storage.store(adjustmentRecordFile);
            inv.setAdjustmentRecordFile(s.storedName());
            inv.setAdjustmentRecordOriginal(s.originalName());
        } else if (isCreate && "ADJUSTED".equals(status)) {
            throw new ToolsException("Cần chọn file biên bản điều chỉnh đã ký.");
        }
    }

    private void deleteAllInvoiceFiles(Invoice inv) {
        storage.delete(inv.getDraftFile());
        storage.delete(inv.getIssuedFile());
        storage.delete(inv.getAdjustmentFile());
        storage.delete(inv.getAdjustmentRecordFile());
    }

    // ── ENRICH: Bơm companyName / companyShortName vào TicketIO ──────────

    @Transactional(readOnly = true)
    public void enrichCompanies(java.util.List<BookingIO> bookings) {
        java.util.Set<Long> ids = new java.util.HashSet<>();
        for (BookingIO b : bookings) {
            if (b.getTickets() == null) continue;
            for (TicketIO t : b.getTickets()) {
                if (t.getCompanyId() != null) ids.add(t.getCompanyId());
            }
        }
        if (ids.isEmpty()) return;

        var map = new java.util.HashMap<Long, vn.cungbay247.vmb.entity.Company>();
        for (var c : companyRepo.findAllById(ids)) map.put(c.getId(), c);

        for (BookingIO b : bookings) {
            if (b.getTickets() == null) continue;
            for (TicketIO t : b.getTickets()) {
                if (t.getCompanyId() == null) continue;
                var c = map.get(t.getCompanyId());
                if (c == null) continue;
                t.setCompanyName(c.getName());
                t.setCompanyShortName(c.getShortName());
            }
        }
    }
}