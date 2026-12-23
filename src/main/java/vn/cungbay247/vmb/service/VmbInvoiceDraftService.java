package vn.cungbay247.vmb.service;

import vn.cungbay247.tools.ToolsException;
import vn.cungbay247.vmb.controller.VmbMapper;
import vn.cungbay247.vmb.dto.VmbInvoiceDraft;
import vn.cungbay247.vmb.dto.VmbInvoiceDraft.Item;
import vn.cungbay247.vmb.dto.VmbInvoiceDraft.Party;
import vn.cungbay247.vmb.entity.*;
import vn.cungbay247.vmb.enumtype.VmbFeeType;
import vn.cungbay247.vmb.repository.BookingRepository;
import vn.cungbay247.vmb.repository.CompanyRepository;
import vn.cungbay247.vmb.repository.PassengerRepository;
import vn.cungbay247.vmb.repository.TicketRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.*;

/**
 * ── 2026-11-15 ──────────────────────────────────────────────────────────
 * Suy ra bản thể hiện hóa đơn NHÁP từ 1 Invoice (các vé của nó), theo quy tắc
 * nghiệp vụ của HNH (khớp 2 hóa đơn mẫu VinVoice):
 *
 *  1. Mỗi item = 1 vé. Booking CÓ số vé → mỗi vé 1 dòng; booking KHÔNG số vé →
 *     gộp 1 dòng, số lượng = số vé.
 *  2. Thuế vé: hành trình có chặng QUỐC TẾ → 0%; chỉ QUỐC NỘI → 8%.
 *  3. Đơn vị tính mặc định = "Vé".
 *  4. Phí thu hộ (collectionFee) của các vé → gộp 1 dòng "Các khoản thu hộ nhà
 *     chức trách", số lượng 1, ĐVT Vé, KHÔNG chịu thuế.
 *  5. Phí xuất vé (issuanceFee) → gộp 1 dòng, tăng số lượng = số vé, ĐVT Vé,
 *     thuế 8%.
 *  6. Dịch vụ (TicketFee: hành lý, chỗ ngồi, fast track…) → mỗi dòng 1 dịch vụ,
 *     tên có hậu tố "(Phí ...)". Thuế lấy theo fee.vatRate; bỏ trống = 8% — dịch
 *     vụ do đơn vị VN bán vẫn chịu thuế dù hành trình có chặng quốc tế.
 *
 * Tên hàng = hành trình (ghép IATA các chặng) + " - " + số vé (hoặc mã booking
 * nếu vé chưa có số); dịch vụ thêm " (nhãn dịch vụ)".
 *
 * Số tiền: lấy giá trị gốc (đã gồm thuế / gross) rồi tách thuế:
 *   vat   = round(gross * rate / (100 + rate))
 *   amount(trước thuế) = gross - vat
 * Quy đổi về VND theo booking.currency + booking.exchangeRate (USD → nhân tỷ
 * giá; VND → giữ nguyên). hnhFee KHÔNG đưa vào hóa đơn (phí nội bộ HNH).
 */
@Service
@RequiredArgsConstructor
public class VmbInvoiceDraftService {

    private final BookingRepository bookingRepository;
    private final TicketRepository ticketRepository;
    private final CompanyRepository companyRepository;
    private final PassengerRepository passengerRepository;

    /** Loại đơn vị hóa đơn. */
    public static final String KIND_GROUP   = "GROUP";
    public static final String KIND_BOOKING = "BOOKING";

    /** Địa chỉ mặc định cho khách lẻ (không có công ty). */
    private static final String RETAIL_ADDRESS = "Thành phố Đồng Nai, Việt Nam";

    /** Ký hiệu hóa đơn mặc định (tạm hardcode — có thể đưa vào cấu hình). */
    private static final String DEFAULT_SERIAL = "1C26MCB";

    /** Thông tin bên bán (HNH) — khớp hóa đơn mẫu; có thể đưa vào cấu hình. */
    private static final Party SELLER = Party.builder()
            .name("CÔNG TY TNHH DU LỊCH 247 CÙNG BAY")
            .address("M4/58, Khu Phố 6, Phường Tân Triều, Thành Phố Đồng Nai, Việt Nam")
            .taxId("3603357220")
            .phone("0901639922")
            .email("yennhu870938@gmail.com")
            .bankAccount("138704070005600")
            .bankName("Ngân Hàng TMCP Phát Triển Thành Phố Hồ Chí Minh")
            .build();

    /** Mã IATA sân bay Việt Nam — dùng để xác định chặng quốc tế. */
    private static final Set<String> VN_AIRPORTS = Set.of(
            "SGN", "HAN", "DAD", "CXR", "PQC", "HPH", "VII", "HUI", "UIH",
            "VCS", "VCL", "BMV", "DLI", "VDO", "TBB", "THD", "DIN", "VKG",
            "CAH", "VCA", "PXU", "VDH");

    @Transactional(readOnly = true)
    public VmbInvoiceDraft build(String kind, Long anchorBookingId) {
        return build(kind, anchorBookingId, null);
    }

    @Transactional(readOnly = true)
    public VmbInvoiceDraft build(String kind, Long anchorBookingId, Long anchorTicketId) {
        Booking anchor = bookingRepository.findById(anchorBookingId)
                .orElseThrow(() -> new ToolsException("Không tìm thấy booking"));
        return buildInternal(kind, anchor, anchorTicketId);
    }

    /**
     * Dựng draft cho 1 đơn vị hóa đơn (booking đã load sẵn).
     *   GROUP   → gom vé của cả group (owner.tickets + vé link từ ngoài).
     *   BOOKING → các vé CHƯA link của booking.
     */
    @Transactional(readOnly = true)
    public VmbInvoiceDraft buildInternal(String kind, Booking anchor) {
        return buildInternal(kind, anchor, null);
    }

    @Transactional(readOnly = true)
    public VmbInvoiceDraft buildInternal(String kind, Booking anchor, Long anchorTicketId) {
        // 2026-12-09: Vé đã HỦY không lên hóa đơn nháp (hủy cả booking → nháp rỗng;
        //   hủy lẻ → nháp chỉ còn vé đang bay). Hóa đơn ĐÃ phát hành không bị đụng.
        List<Ticket> tickets = ticketsFor(kind, anchor, anchorTicketId).stream()
                .filter(t -> !vn.cungbay247.vmb.controller.VmbMapper.ticketRefunded(t))
                .toList();

        List<Item> items = new ArrayList<>();

        // ── Thứ tự dòng: vé trước (số nhỏ → lớn, dịch vụ kề ngay sau vé của nó),
        //    rồi Phí xuất vé, cuối cùng là Các khoản thu hộ nhà chức trách. ──
        List<Ticket> numbered = new ArrayList<>();
        Map<Long, List<Ticket>> unnumbered = new LinkedHashMap<>();
        for (Ticket t : tickets) {
            if (t.getTicketNumber() != null && !t.getTicketNumber().isBlank()) numbered.add(t);
            else unnumbered.computeIfAbsent(t.getBooking() == null ? -1L : t.getBooking().getId(),
                    k -> new ArrayList<>()).add(t);
        }
        numbered.sort(Comparator.comparingLong(t -> ticketNumKey(t.getTicketNumber())));

        // (1) Vé CÓ số vé: số nhỏ trước; dịch vụ của vé nằm ngay sau vé đó.
        for (Ticket t : numbered) {
            Booking b = t.getBooking();
            int rate = internationalVatRate(b);
            long gross = toVnd(t.getBasePrice(), b);
            if (gross > 0) items.add(lineFromGross(0, join(routeConcat(b), t.getTicketNumber()), 1, gross, rate));
            addServiceLines(items, t, b);
        }
        // (2) Vé CHƯA có số: gộp 1 dòng/booking (SL = số vé), kèm dịch vụ.
        for (List<Ticket> grp : unnumbered.values()) {
            Booking b = grp.get(0).getBooking();
            int rate = internationalVatRate(b);
            long gross = 0;
            for (Ticket t : grp) gross += toVnd(t.getBasePrice(), b);
            if (gross > 0) items.add(lineFromGross(0, join(routeConcat(b), safe(b.getBookingCode())), grp.size(), gross, rate));
            for (Ticket t : grp) addServiceLines(items, t, b);
        }

        // (3) Phí xuất vé — gộp 1 dòng, SL = số vé, thuế 8%.
        long issuanceGross = 0;
        int issuanceQty = 0;
        for (Ticket t : tickets) {
            long g = toVnd(t.getIssuanceFee(), t.getBooking());
            if (g > 0) { issuanceGross += g; issuanceQty++; }
        }
        if (issuanceGross > 0) {
            items.add(lineFromGross(0, "Phí xuất vé", Math.max(1, issuanceQty), issuanceGross, 8));
        }

        // (4) Các khoản thu hộ nhà chức trách — SL 1, KHÔNG chịu thuế (cuối cùng).
        long collectGross = 0;
        for (Ticket t : tickets) collectGross += toVnd(t.getCollectionFee(), t.getBooking());
        if (collectGross > 0) {
            items.add(Item.builder()
                    .no(0).name("Các khoản thu hộ nhà chức trách").unit("Vé").qty(1)
                    .unitPrice(collectGross).amount(collectGross)
                    .vatRateText("KCT").vatAmount(0).total(collectGross)
                    .build());
        }

        // Đánh lại STT theo đúng thứ tự đã sắp.
        for (int i = 0; i < items.size(); i++) items.get(i).setNo(i + 1);

        long amountBeforeTax = items.stream().mapToLong(Item::getAmount).sum();
        long vatTotal = items.stream().mapToLong(Item::getVatAmount).sum();
        long grandTotal = items.stream().mapToLong(Item::getTotal).sum();

        Party buyer = resolveBuyer(tickets, anchor);

        return VmbInvoiceDraft.builder()
                .invoiceId(anchor.getId())
                .status("DRAFT")
                .serial(DEFAULT_SERIAL)
                .invoiceNo(null)
                .dateText(todayText())
                .paymentMethod("TM/CK")
                .currencyCode("VND")
                .seller(SELLER)
                .buyer(buyer)
                .items(items)
                .amountBeforeTax(amountBeforeTax)
                .vatTotal(vatTotal)
                .grandTotal(grandTotal)
                .ticketCount(tickets.size())
                .amountInWords(capitalize(dongToWords(grandTotal)))
                .build();
    }

    // ── Gom vé cho 1 đơn vị hóa đơn ───────────────────────────────────────

    /**
     * GROUP(owner): vé của owner (toàn bộ) + vé link từ booking khác
     *   (linkedBookingId = owner.id). BOOKING(b): các vé của b CHƯA link
     *   (linkedBookingId null).
     */
    public List<Ticket> ticketsFor(String kind, Booking anchor) {
        return ticketsFor(kind, anchor, null);
    }

    /**
     * Như trên; nếu GROUP + anchorTicketId != null → chỉ vé của NHÓM TÁCH
     * (hóa đơn theo từng vé) neo vào anchorTicketId.
     */
    public List<Ticket> ticketsFor(String kind, Booking anchor, Long anchorTicketId) {
        if (anchorTicketId != null) {
            List<Ticket> sub = partitionsOf(kind, anchor).get(anchorTicketId);
            if (sub != null) return sub;
        }
        return baseTickets(kind, anchor);
    }

    /** Toàn bộ vé của đơn vị hóa đơn, chưa xét việc tách nhóm. */
    private List<Ticket> baseTickets(String kind, Booking anchor) {
        List<Ticket> result = new ArrayList<>();
        Set<Long> seen = new HashSet<>();
        if (KIND_GROUP.equalsIgnoreCase(kind)) {
            if (anchor.getTickets() != null) {
                for (Ticket t : anchor.getTickets()) {
                    if (t.getId() != null && seen.add(t.getId())) result.add(t);
                }
            }
            for (Ticket t : ticketRepository.findByLinkedBookingId(anchor.getId())) {
                if (t.getId() != null && seen.add(t.getId())) result.add(t);
            }
        } else { // BOOKING: vé chưa link
            if (anchor.getTickets() != null) {
                for (Ticket t : anchor.getTickets()) {
                    if (t.getLinkedBookingId() == null && t.getId() != null && seen.add(t.getId()))
                        result.add(t);
                }
            }
        }
        return result;
    }

    /**
     * Chia một danh sách vé theo số nhóm hóa đơn người dùng đặt tay
     * ({@link Ticket#getInvoiceSplitNo()}). Vé cùng số đi chung một hóa đơn,
     * vé chưa đặt số gom vào nhóm 0. Trả MAP RỖNG khi chỉ có một nhóm —
     * nghĩa là không tách, giữ nguyên hành vi cũ.
     */
    public static LinkedHashMap<Long, List<Ticket>> splitByInvoiceNo(List<Ticket> tickets) {
        TreeMap<Integer, List<Ticket>> byNo = new TreeMap<>();
        for (Ticket t : tickets) {
            Integer no = t.getInvoiceSplitNo();
            byNo.computeIfAbsent(no == null ? 0 : no, k -> new ArrayList<>()).add(t);
        }
        LinkedHashMap<Long, List<Ticket>> out = new LinkedHashMap<>();
        if (byNo.size() <= 1) return out;
        for (List<Ticket> grp : byNo.values()) {
            Long anchorId = null;
            for (Ticket t : grp) {
                if (t.getId() != null && (anchorId == null || t.getId() < anchorId)) anchorId = t.getId();
            }
            if (anchorId != null) out.put(anchorId, grp);
        }
        return out;
    }

    /**
     * Mọi đơn vị hóa đơn của một booking theo {@code kind}. Hai tầng tách:
     *   1. link CẤP VÉ giữa các booking trong group (cũ)
     *   2. số nhóm người dùng đặt tay ngay trong booking (mới)
     * Trả MAP RỖNG = không tách, cả booking (hoặc cả group) là một hóa đơn.
     */
    public LinkedHashMap<Long, List<Ticket>> partitionsOf(String kind, Booking anchor) {
        if (!KIND_GROUP.equalsIgnoreCase(kind)) {
            return splitByInvoiceNo(baseTickets(kind, anchor));
        }
        LinkedHashMap<Long, List<Ticket>> byLink = ticketPartitions(anchor);
        if (byLink.isEmpty()) return splitByInvoiceNo(baseTickets(kind, anchor));

        LinkedHashMap<Long, List<Ticket>> out = new LinkedHashMap<>();
        for (Map.Entry<Long, List<Ticket>> e : byLink.entrySet()) {
            LinkedHashMap<Long, List<Ticket>> sub = splitByInvoiceNo(e.getValue());
            if (sub.isEmpty()) out.put(e.getKey(), e.getValue());
            else out.putAll(sub);
        }
        return out;
    }

    /**
     * Phân nhóm vé của GROUP(owner) theo link CẤP VÉ (linkedTicketIds của vé
     * member). Mỗi nhóm = 1 hóa đơn, neo vào vé CHỦ nhỏ nhất trong nhóm.
     *   - Không member nào có linkedTicketIds cụ thể → trả MAP RỖNG (group xử
     *     lý như 1 hóa đơn gộp như cũ — tương thích case 1 & 2).
     *   - Có link cấp vé → union-find: mỗi vé member nối với các vé chủ nó chọn
     *     (chọn rỗng = nối toàn bộ vé chủ). Thành phần liên thông = 1 hóa đơn.
     */
    public LinkedHashMap<Long, List<Ticket>> ticketPartitions(Booking owner) {
        LinkedHashMap<Long, List<Ticket>> out = new LinkedHashMap<>();
        if (owner == null || owner.getId() == null) return out;

        List<Ticket> ownerTickets = new ArrayList<>();
        if (owner.getTickets() != null) {
            for (Ticket t : owner.getTickets()) if (t.getId() != null) ownerTickets.add(t);
        }
        List<Ticket> members = ticketRepository.findByLinkedBookingId(owner.getId());

        boolean ticketLevel = false;
        for (Ticket m : members) {
            if (m.getLinkedTicketIds() != null && !m.getLinkedTicketIds().isBlank()) {
                ticketLevel = true;
                break;
            }
        }
        if (!ticketLevel) return out;

        Set<Long> ownerIds = new HashSet<>();
        for (Ticket t : ownerTickets) ownerIds.add(t.getId());

        Map<Long, Ticket> byId = new LinkedHashMap<>();
        for (Ticket t : ownerTickets) byId.put(t.getId(), t);
        for (Ticket m : members) if (m.getId() != null) byId.putIfAbsent(m.getId(), m);

        Map<Long, Long> parent = new HashMap<>();
        for (Long id : byId.keySet()) parent.put(id, id);

        for (Ticket m : members) {
            if (m.getId() == null) continue;
            List<Long> refs = VmbMapper.parseCsvIds(m.getLinkedTicketIds());
            boolean matched = false;
            if (refs != null) {
                for (Long r : refs) {
                    if (ownerIds.contains(r)) {
                        union(parent, m.getId(), r);
                        matched = true;
                    }
                }
            }
            if (!matched) {
                for (Long oid : ownerIds) union(parent, m.getId(), oid);
            }
        }

        Map<Long, List<Ticket>> comps = new LinkedHashMap<>();
        for (Map.Entry<Long, Ticket> e : byId.entrySet()) {
            comps.computeIfAbsent(find(parent, e.getKey()), k -> new ArrayList<>()).add(e.getValue());
        }

        List<long[]> order = new ArrayList<>();
        Map<Long, List<Ticket>> byAnchor = new HashMap<>();
        for (List<Ticket> comp : comps.values()) {
            Long anchor = null;
            for (Ticket t : comp) {
                if (ownerIds.contains(t.getId()) && (anchor == null || t.getId() < anchor)) anchor = t.getId();
            }
            if (anchor == null) {
                for (Ticket t : comp) if (anchor == null || t.getId() < anchor) anchor = t.getId();
            }
            byAnchor.put(anchor, comp);
            order.add(new long[]{anchor});
        }
        order.sort(Comparator.comparingLong(a -> a[0]));
        for (long[] a : order) out.put(a[0], byAnchor.get(a[0]));
        return out;
    }

    private static Long find(Map<Long, Long> parent, Long x) {
        Long root = x;
        while (!parent.get(root).equals(root)) root = parent.get(root);
        while (!parent.get(x).equals(x)) {
            Long next = parent.get(x);
            parent.put(x, root);
            x = next;
        }
        return root;
    }

    private static void union(Map<Long, Long> parent, Long a, Long b) {
        Long ra = find(parent, a), rb = find(parent, b);
        if (!ra.equals(rb)) parent.put(ra, rb);
    }

    // ── Helpers ───────────────────────────────────────────────────────────

    /** Tạo 1 dòng từ tổng GROSS (đã gồm thuế) + thuế suất %. */
    private static Item lineFromGross(int no, String name, long qty, long gross, int ratePct) {
        long vat = ratePct <= 0 ? 0 : Math.round(gross * (double) ratePct / (100.0 + ratePct));
        long amount = gross - vat;
        long unit = qty <= 0 ? amount : Math.round(amount / (double) qty);
        return Item.builder()
                .no(no).name(name).unit("Vé").qty(qty)
                .unitPrice(unit).amount(amount)
                .vatRateText(ratePct <= 0 ? "0%" : ratePct + "%")
                .vatAmount(vat).total(gross)
                .build();
    }

    /** Thêm các dòng DỊCH VỤ (TicketFee) của 1 vé, đặt ngay sau vé đó. */
    private static void addServiceLines(List<Item> items, Ticket t, Booking b) {
        if (t.getFees() == null) return;
        String route = routeConcat(b);
        for (TicketFee f : t.getFees()) {
            long gross = toVndFee(f, b);
            if (gross == 0) continue;
            String ref = (f.getTicketNumber() != null && !f.getTicketNumber().isBlank())
                    ? f.getTicketNumber()
                    : (t.getTicketNumber() != null && !t.getTicketNumber().isBlank()
                    ? t.getTicketNumber() : safe(b.getBookingCode()));
            items.add(lineFromGross(0, join(route, ref) + " (" + VmbFeeType.labelOf(f.getFeeType()) + ")",
                    1, gross, serviceVatRate(f)));
        }
    }

    /** Thuế suất của 1 dòng dịch vụ: lấy theo fee.vatRate, bỏ trống = 8%. */
    private static int serviceVatRate(TicketFee f) {
        Integer v = f.getVatRate();
        if (v == null) return 8;
        return (v == 0 || v == 5 || v == 8 || v == 10) ? v : 8;
    }

    /** Khóa sắp xếp số vé: số nhỏ trước; không parse được → xuống cuối. */
    private static long ticketNumKey(String s) {
        if (s == null) return Long.MAX_VALUE;
        String digits = s.replaceAll("[^0-9]", "");
        if (digits.isEmpty()) return Long.MAX_VALUE;
        try { return Long.parseLong(digits); } catch (Exception e) { return Long.MAX_VALUE; }
    }

    /** 0% nếu hành trình có chặng quốc tế, ngược lại 8%. */
    private int internationalVatRate(Booking b) {
        if (b == null || b.getSegments() == null) return 8;
        for (BookingSegment s : b.getSegments()) {
            if (!isVn(s.getFromCode()) || !isVn(s.getToCode())) return 0;
        }
        return 8;
    }

    private static boolean isVn(String iata) {
        return iata != null && VN_AIRPORTS.contains(iata.trim().toUpperCase());
    }

    /** Ghép IATA các chặng: [(HAN,NRT),(HND,HAN)] → "HANNRTHNDHAN". */
    private static String routeConcat(Booking b) {
        if (b == null) return "";
        if (b.getSegments() != null && !b.getSegments().isEmpty()) {
            List<String> codes = new ArrayList<>();
            for (BookingSegment s : b.getSegments()) {
                String from = safe(s.getFromCode()).trim().toUpperCase();
                String to = safe(s.getToCode()).trim().toUpperCase();
                String last = codes.isEmpty() ? null : codes.get(codes.size() - 1);
                if (!from.isEmpty() && !from.equals(last)) codes.add(from);
                if (!to.isEmpty()) codes.add(to);
            }
            return String.join("", codes);
        } else if (b.getRouteStr() != null) {
            return b.getRouteStr().replaceAll("[^A-Za-z0-9]", "").toUpperCase();
        }
        return "";
    }

    private static String join(String route, String ref) {
        if (route == null || route.isBlank()) return safe(ref);
        if (ref == null || ref.isBlank()) return route;
        return route + " - " + ref;
    }

    private Party resolveBuyer(List<Ticket> tickets, Booking anchor) {
        // ── Công ty THẬT: có vé gắn công ty (KHÔNG tính công ty mặc định
        //   "Khách lẻ") → hóa đơn dạng công ty. Đơn vị = tên cty, MST = taxId,
        //   địa chỉ = địa chỉ cty; không cần giấy tờ cá nhân.
        Company realCompany = null;
        for (Ticket t : tickets) {
            if (t.getCompanyId() == null) continue;
            Company c = companyRepository.findById(t.getCompanyId()).orElse(null);
            if (c != null && !isWalkInCompany(c)) { realCompany = c; break; }
        }
        if (realCompany != null) {
            return Party.builder()
                    .company(true)
                    .name(realCompany.getName()).taxId(realCompany.getTaxId())
                    .address(realCompany.getAddress())
                    .phone(realCompany.getPhone()).email(realCompany.getEmail())
                    .build();
        }

        // ── Khách lẻ (không công ty, hoặc công ty mặc định "Khách lẻ") ──────
        //   (1) Ưu tiên TUYỆT ĐỐI vé NGƯỜI DÙNG đã chọn ở booking
        //       (Booking.invoiceBuyerTicketId) — UI chủ động, BE không tự đoán.
        Ticket userChosen = findUserChosenBuyerTicket(tickets, anchor);
        if (userChosen != null) return buildRetailParty(userChosen);

        //   (2) Chưa chọn → tự suy ra: 1 vé → chính người đó; nhiều vé → chọn 1
        //       người, ƯU TIÊN người CÓ CCCD/Hộ chiếu để hóa đơn hợp lệ.
        Ticket autoT = null, fallbackT = null;
        for (Ticket t : tickets) {
            if (fallbackT == null && t.getPassengerName() != null && !t.getPassengerName().isBlank())
                fallbackT = t;
            if (t.getPassengerId() == null) continue;
            Passenger p = passengerRepository.findById(t.getPassengerId()).orElse(null);
            if (p == null) continue;
            if (pickDocument(p, t.getPassengerDocumentType()) != null) { autoT = t; break; }
        }
        if (autoT == null) autoT = fallbackT != null ? fallbackT : (tickets.isEmpty() ? null : tickets.get(0));
        return buildRetailParty(autoT);
    }

    /** Vé người dùng CHỌN làm bên mua (ưu tiên lựa chọn của anchor). */
    private static Ticket findUserChosenBuyerTicket(List<Ticket> tickets, Booking anchor) {
        Long anchorPick = anchor != null ? anchor.getInvoiceBuyerTicketId() : null;
        if (anchorPick != null) {
            for (Ticket t : tickets) if (anchorPick.equals(t.getId())) return t;
        }
        for (Ticket t : tickets) {
            Booking tb = t.getBooking();
            Long pick = tb != null ? tb.getInvoiceBuyerTicketId() : null;
            if (pick != null && pick.equals(t.getId())) return t;
        }
        return null;
    }

    /** Dựng Party khách lẻ từ 1 vé: tên khách + địa chỉ Đồng Nai + CCCD/Hộ chiếu. */
    private Party buildRetailParty(Ticket t) {
        String personName = null, docType = null, docNumber = null;
        if (t != null) {
            personName = t.getPassengerName();
            if (t.getPassengerId() != null) {
                Passenger p = passengerRepository.findById(t.getPassengerId()).orElse(null);
                if (p != null) {
                    if (p.getFullName() != null && !p.getFullName().isBlank()) personName = p.getFullName();
                    PassengerDocument d = pickDocument(p, t.getPassengerDocumentType());
                    if (d != null) { docType = docLabel(d.getType()); docNumber = d.getDocNumber(); }
                }
            }
        }
        return Party.builder()
                .company(false)
                .personName(personName)
                .address(RETAIL_ADDRESS)
                .documentType(docType)
                .documentNumber(docNumber)
                .build();
    }

    /** Công ty mặc định "Khách lẻ" (seed) — coi như KHÔNG phải công ty thật. */
    private static boolean isWalkInCompany(Company c) {
        return c != null && PassengerService.DEFAULT_COMPANY_NAME.equalsIgnoreCase(c.getName());
    }

    /** Chọn giấy tờ: ưu tiên loại đã gán trên vé, rồi CCCD, rồi Hộ chiếu. */
    private static PassengerDocument pickDocument(Passenger p, String preferType) {
        PassengerDocument cccd = null, pp = null, preferred = null;
        for (PassengerDocument d : p.getDocuments()) {
            if (d.getDocNumber() == null || d.getDocNumber().isBlank()) continue;
            if (preferType != null && preferType.equalsIgnoreCase(d.getType())) preferred = d;
            if (PassengerDocument.TYPE_CCCD.equalsIgnoreCase(d.getType())) cccd = d;
            if (PassengerDocument.TYPE_PASSPORT.equalsIgnoreCase(d.getType())) pp = d;
        }
        if (preferred != null) return preferred;
        return cccd != null ? cccd : pp;
    }

    private static String docLabel(String type) {
        if (PassengerDocument.TYPE_PASSPORT.equalsIgnoreCase(type)) return "Hộ chiếu";
        if (PassengerDocument.TYPE_CCCD.equalsIgnoreCase(type)) return "CCCD";
        return type;
    }

    /** base/collection/issuance → VND theo booking.currency + exchangeRate. */
    private static long toVnd(String value, Booking b) {
        double v = parseMoney(value);
        if (v == 0) return 0;
        boolean usd = b != null && "USD".equalsIgnoreCase(b.getCurrency());
        double rate = b == null ? 0 : parseMoney(b.getExchangeRate());
        return Math.round(usd ? v * rate : v);
    }

    /** TicketFee → VND (fee có currency riêng; hnhFee không qua đây). */
    private static long toVndFee(TicketFee f, Booking b) {
        double v = parseMoney(f.getAmount());
        if (v == 0) return 0;
        String cur = (f.getCurrency() == null || f.getCurrency().isBlank())
                ? (b == null ? "VND" : b.getCurrency()) : f.getCurrency();
        double rate = b == null ? 0 : parseMoney(b.getExchangeRate());
        return Math.round("USD".equalsIgnoreCase(cur) ? v * rate : v);
    }

    /** Parse chuỗi tiền định dạng VN ("25.087.664" / "833,90"). */
    private static double parseMoney(String s) {
        if (s == null || s.isBlank()) return 0;
        String t = s.trim();
        int lc = t.lastIndexOf(','), ld = t.lastIndexOf('.');
        String n;
        if (lc >= 0) {
            n = (lc > ld) ? t.replace(".", "").replace(",", ".") : t.replace(",", "");
        } else if (ld >= 0) {
            int dc = t.length() - t.replace(".", "").length();
            int ad = t.length() - ld - 1;
            n = (dc > 1 || (ad == 3 && ld > 0)) ? t.replace(".", "") : t;
        } else n = t;
        try { return Double.parseDouble(n); } catch (Exception e) { return 0; }
    }

    private static String safe(String s) { return s == null ? "" : s; }

    private String todayText() {
        ZonedDateTime now = ZonedDateTime.now(ZoneId.of("Asia/Ho_Chi_Minh"));
        return "Ngày " + now.getDayOfMonth() + " tháng " + now.getMonthValue()
                + " năm " + now.getYear();
    }

    // ── Số tiền bằng chữ (VND) ────────────────────────────────────────────
    private static final String[] DV = {
            "", "một", "hai", "ba", "bốn", "năm", "sáu", "bảy", "tám", "chín"};

    private static String capitalize(String s) {
        if (s == null || s.isEmpty()) return s;
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    private static String dongToWords(long amount) {
        if (amount == 0) return "không đồng";
        long n = Math.abs(amount);
        String[] units = {"", " nghìn", " triệu", " tỷ"};
        List<String> parts = new ArrayList<>();
        int groupIdx = 0;
        while (n > 0 && groupIdx < units.length + 1) {
            int group = (int) (n % 1000);
            n /= 1000;
            if (group != 0) {
                // full = còn nhóm cao hơn phía trước → cần đệm "không trăm".
                // Nhóm cao nhất (n đã = 0) thì KHÔNG đệm.
                String w = readGroup(group, n > 0);
                int ui = Math.min(groupIdx, units.length - 1);
                parts.add(0, w + units[ui]);
            }
            groupIdx++;
        }
        String s = String.join(" ", parts).replaceAll("\\s+", " ").trim();
        return s + " đồng";
    }

    /** Đọc 1 nhóm 3 chữ số. full = có phải đệm "không trăm" cho nhóm cao hơn. */
    private static String readGroup(int num, boolean full) {
        int tram = num / 100, chuc = (num % 100) / 10, dv = num % 10;
        StringBuilder sb = new StringBuilder();
        if (tram > 0 || full) {
            sb.append(DV[tram]).append(" trăm");
        }
        if (chuc == 0) {
            if (dv > 0) {
                if (tram > 0 || full) sb.append(" lẻ");
                sb.append(" ").append(DV[dv]);
            }
        } else if (chuc == 1) {
            sb.append(" mười");
            if (dv == 5) sb.append(" lăm");
            else if (dv > 0) sb.append(" ").append(DV[dv]);
        } else {
            sb.append(" ").append(DV[chuc]).append(" mươi");
            if (dv == 1) sb.append(" mốt");
            else if (dv == 5) sb.append(" lăm");
            else if (dv > 0) sb.append(" ").append(DV[dv]);
        }
        return sb.toString().trim();
    }

    // ── Tên file PDF tải xuống (dùng chung cho nút HĐ Nháp + báo cáo) ──────

    /**
     * Dựng tên file PDF tải xuống cho 1 bản thể hiện hóa đơn nháp.
     *
     *   - Hóa đơn TÁCH theo vé ({@code split = true}, tức có anchorTicketId) và
     *     rút được tên khách:
     *         "Draft-Invoice-&lt;tên khách&gt;-&lt;số vé | mã booking&gt;.pdf"
     *   - Hóa đơn CHUNG cả booking/group ({@code split = false}) — giữ nguyên
     *     quy ước cũ:
     *         "Draft-Invoice-&lt;id1&gt;-&lt;id2&gt;-....pdf"
     *   - Không rút được token nào (vé lẻ chưa rõ số) → "Draft-Invoice.pdf".
     *
     * Token lấy từ các dòng vé của draft: ưu tiên SỐ VÉ, vé chưa có số thì dùng
     * MÃ BOOKING (xem {@link #invoiceTokens}). Vé KHÔNG có số vé sẽ không tách
     * được hóa đơn (phía split chỉ bật khi có số vé), nên nhánh split luôn có
     * token thật; token rỗng chỉ xảy ra ở hóa đơn chung.
     */
    public static String downloadFileName(VmbInvoiceDraft draft, boolean split) {
        LinkedHashSet<String> ids = invoiceTokens(draft);
        if (ids.isEmpty()) return "Draft-Invoice.pdf";
        String tokens = String.join("-", ids);
        if (split) {
            String buyer = sanitizeNamePart(buyerLabel(draft));
            if (buyer != null && !buyer.isEmpty()) {
                return "Draft-Invoice-" + buyer + "-" + tokens + ".pdf";
            }
        }
        return "Draft-Invoice-" + tokens + ".pdf";
    }

    /**
     * Rút danh sách token (SỐ VÉ ưu tiên, fallback MÃ BOOKING) từ các dòng vé
     * của draft. Mỗi dòng vé có name dạng "&lt;hành trình&gt; - &lt;token&gt;";
     * lấy phần sau " - " cuối cùng. Bỏ các dòng không phải vé:
     *   - "Phí xuất vé"
     *   - "Các khoản thu hộ..."
     *   - Dòng dịch vụ (tên kết thúc bằng ")") — chỉ chú thích phí của vé đó.
     * Token trùng (nhiều dịch vụ cùng vé/booking) được dedup bằng LinkedHashSet.
     */
    private static LinkedHashSet<String> invoiceTokens(VmbInvoiceDraft draft) {
        LinkedHashSet<String> ids = new LinkedHashSet<>();
        if (draft == null || draft.getItems() == null) return ids;
        for (var item : draft.getItems()) {
            String name = item.getName();
            if (name == null || name.isBlank()) continue;
            String trimmed = name.trim();
            if (trimmed.equals("Phí xuất vé")) continue;
            if (trimmed.startsWith("Các khoản thu hộ")) continue;
            if (trimmed.endsWith(")")) continue;
            int lastDash = trimmed.lastIndexOf(" - ");
            String token = lastDash >= 0 ? trimmed.substring(lastDash + 3).trim() : trimmed;
            String safe = token.replaceAll("[^A-Za-z0-9]", "");
            if (!safe.isEmpty()) ids.add(safe);
        }
        return ids;
    }

    /** Tên khách để đưa vào tên file: khách lẻ → họ tên; công ty → tên đơn vị. */
    private static String buyerLabel(VmbInvoiceDraft draft) {
        Party b = draft == null ? null : draft.getBuyer();
        if (b == null) return null;
        String n = b.isCompany() ? b.getName() : b.getPersonName();
        if (n == null || n.isBlank()) n = b.getPersonName();
        if (n == null || n.isBlank()) n = b.getName();
        return (n == null || n.isBlank()) ? null : n.trim();
    }

    /** Bỏ ký tự cấm trong tên file, GIỮ chữ có dấu tiếng Việt + khoảng trắng. */
    private static String sanitizeNamePart(String s) {
        if (s == null) return "";
        return s.replaceAll("[\\\\/:*?\"<>|]+", " ")
                .replaceAll("\\s+", " ")
                .trim();
    }
}