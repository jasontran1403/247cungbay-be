package vn.cungbay247.vmb.controller;

import vn.cungbay247.vmb.dto.VmbDtos.*;
import vn.cungbay247.vmb.entity.*;
import vn.cungbay247.vmb.enumtype.VmbFeeType;

import java.util.List;

/**
 * Entity → IO. URL sinh runtime để dễ đổi prefix mà không migrate DB.
 */
public final class VmbMapper {

    private VmbMapper() {}

    private static final String FILE_PREFIX = "/vmb-files/";

    public static String urlOf(String storedName) {
        return (storedName == null || storedName.isBlank()) ? null : FILE_PREFIX + storedName;
    }

    /** CSV storedName → list URL (bỏ phần tử rỗng). */
    public static List<String> urlsOf(String csv) {
        if (csv == null || csv.isBlank()) return List.of();
        return java.util.Arrays.stream(csv.split(","))
                .map(String::trim).filter(s -> !s.isEmpty())
                .map(VmbMapper::urlOf).toList();
    }

    /** Biên bản hãng hoàn: gộp file legacy (refundRecordFile) + nhiều file mới. */
    public static List<String> recordUrls(Booking b) {
        List<String> out = new java.util.ArrayList<>();
        String legacy = urlOf(b.getRefundRecordFile());
        if (legacy != null) out.add(legacy);
        out.addAll(urlsOf(b.getRefundRecordFiles()));
        return out;
    }

    // ── 2026-12-09: Trạng thái HỦY VÉ hiệu lực của 1 vé ────────────────────
    //   Ưu tiên cờ CẤP VÉ (per-ticket). Nếu vé CHƯA có cờ riêng (airlineRefunded
    //   == null) → fallback cờ CẤP BOOKING để dữ liệu hủy CŨ (hủy cả booking)
    //   vẫn hiển thị đúng, không cần backfill.
    private static boolean hasOwnRefund(Ticket t) { return t.getAirlineRefunded() != null; }
    public static boolean ticketRefunded(Ticket t) {
        if (hasOwnRefund(t)) return Boolean.TRUE.equals(t.getAirlineRefunded());
        Booking b = t.getBooking();
        return b != null && Boolean.TRUE.equals(b.getAirlineRefunded());
    }
    public static boolean ticketMoneyBack(Ticket t) {
        if (hasOwnRefund(t)) return Boolean.TRUE.equals(t.getRefundMoneyBack());
        Booking b = t.getBooking();
        return b != null && Boolean.TRUE.equals(b.getRefundMoneyBack());
    }
    public static boolean ticketCustomerRefunded(Ticket t) {
        if (hasOwnRefund(t)) return Boolean.TRUE.equals(t.getCustomerRefunded());
        Booking b = t.getBooking();
        return b != null && Boolean.TRUE.equals(b.getCustomerRefunded());
    }
    public static List<String> ticketRecordUrls(Ticket t) {
        if (hasOwnRefund(t)) return urlsOf(t.getRefundRecordFiles());
        Booking b = t.getBooking();
        return b != null ? recordUrls(b) : List.of();
    }
    public static List<String> ticketProofUrls(Ticket t) {
        if (hasOwnRefund(t)) return urlsOf(t.getRefundProofFiles());
        Booking b = t.getBooking();
        return b != null ? urlsOf(b.getRefundProofFiles()) : List.of();
    }
    private static String ticketRefundNote(Ticket t) {
        if (hasOwnRefund(t)) return t.getRefundNote();
        Booking b = t.getBooking();
        return b != null ? b.getRefundNote() : null;
    }
    private static Long ticketRefundedAt(Ticket t) {
        if (hasOwnRefund(t)) return t.getRefundedAt();
        Booking b = t.getBooking();
        return b != null ? b.getRefundedAt() : null;
    }

    /** Tổng hợp trạng thái hủy ở cấp BOOKING từ các vé (+ gộp file biên bản/bằng chứng). */
    public record RefundAgg(boolean all, boolean partial, boolean moneyBack,
                            boolean customer, List<String> records, List<String> proofs) {}
    public static RefundAgg refundAgg(Booking b) {
        List<Ticket> tks = b.getTickets() == null ? List.of() : b.getTickets();
        long refCount = tks.stream().filter(VmbMapper::ticketRefunded).count();
        boolean legacy = Boolean.TRUE.equals(b.getAirlineRefunded());
        boolean all = (!tks.isEmpty() && refCount == tks.size()) || (tks.isEmpty() && legacy);
        boolean any = refCount > 0 || legacy;
        boolean partial = any && !all;
        boolean moneyBack = refCount > 0 && tks.stream().filter(VmbMapper::ticketRefunded).allMatch(VmbMapper::ticketMoneyBack);
        boolean customer = refCount > 0 && tks.stream().filter(VmbMapper::ticketRefunded).allMatch(VmbMapper::ticketCustomerRefunded);
        // File cấp booking = legacy của booking + gộp file của các vé đã hủy (để
        //   RefundInfoModal cấp booking vẫn thấy đủ trong lúc FE chưa per-vé hẳn).
        List<String> records = new java.util.ArrayList<>(recordUrls(b));
        List<String> proofs  = new java.util.ArrayList<>(urlsOf(b.getRefundProofFiles()));
        for (Ticket t : tks) if (hasOwnRefund(t)) {
            records.addAll(urlsOf(t.getRefundRecordFiles()));
            proofs.addAll(urlsOf(t.getRefundProofFiles()));
        }
        // Biên bản/bằng chứng được lưu TRÙNG trên mỗi vé cùng đợt hủy → gộp distinct.
        return new RefundAgg(all, partial, moneyBack, customer,
                records.stream().distinct().toList(), proofs.stream().distinct().toList());
    }

    // ── BOOKING ────────────────────────────────────────────────

    public static BookingIO toBookingIO(Booking b) {
        return toBookingIO(b, List.of(), null);
    }

    /**
     * ── 2026-10-16 v2 ─────────────────────────────────────
     * Model mới: invoice "ké" đã được lưu bản sao vật lý ở bảng vmb_invoice
     * (sourceInvoiceId != null) → không cần merge runtime. BookingIO.invoices
     * giờ chỉ chứa invoices của chính booking này (gồm cả mirror).
     *
     * linkedBookings param: các booking khác cùng group (từ service.findLinkedBookings).
     * ownerBookingCode: mã của owner (nếu b là member).
     */
    public static BookingIO toBookingIO(Booking b, List<Booking> linkedBookings, String ownerBookingCode) {
        return toBookingIO(b, linkedBookings, ownerBookingCode, null);
    }

    /**
     * ── 2026-11-12 cross-booking cấp vé ─────────────────────────────
     * Overload có thêm {@code crossInvoices}: các invoice ở booking khác
     * nhưng có vé của b. Dùng cho FE mới. Caller cũ (chưa truyền) vẫn hoạt
     * động qua overload trên nhưng mất phần cross.
     */
    public static BookingIO toBookingIO(Booking b, List<Booking> linkedBookings, String ownerBookingCode,
                                        List<Invoice> crossInvoices) {
        // 2026-12-02: một scope có thể có nhiều mặt vé. Trả về cả danh sách;
        // trường số ít giữ lại là file đầu tiên cho các màn hình cũ.
        List<TicketFileIO> bookingFaces = new java.util.ArrayList<>();
        java.util.Map<Long, List<TicketFileIO>> facesByTicket = new java.util.HashMap<>();
        b.getTicketFiles().stream()
                .sorted(java.util.Comparator.comparing(TicketFile::getId,
                        java.util.Comparator.nullsLast(java.util.Comparator.naturalOrder())))
                .forEach(f -> {
                    if (f.getTicket() == null) bookingFaces.add(toTicketFileIO(f));
                    else facesByTicket.computeIfAbsent(f.getTicket().getId(), k -> new java.util.ArrayList<>())
                            .add(toTicketFileIO(f));
                });
        TicketFileIO bookingFace = bookingFaces.isEmpty() ? null : bookingFaces.get(0);
        java.util.Map<Long, TicketFileIO> byTicket = new java.util.HashMap<>();
        facesByTicket.forEach((id, list) -> byTicket.put(id, list.get(0)));

        // 2026-11-12: Map id → bookingCode cho linkedBookingId của ticket.
        //   Nguồn: self + linkedBookings (chủ thường trong đây khi b là member).
        java.util.Map<Long, String> codeById = new java.util.HashMap<>();
        if (b.getId() != null) codeById.put(b.getId(), b.getBookingCode());
        for (Booking o : linkedBookings) {
            if (o != null && o.getId() != null) codeById.put(o.getId(), o.getBookingCode());
        }
        List<TicketIO> tickets = b.getTickets().stream()
                .map(t -> toTicketIO(t, byTicket.get(t.getId()), codeById::get,
                        facesByTicket.get(t.getId())))
                .toList();

        // 2026-12-09: tổng hợp trạng thái hủy cấp booking từ các vé.
        RefundAgg ra = refundAgg(b);

        // ── 2026-11-12 cross-booking cấp vé ───────────────────────────────
        //   invoices gộp 2 nhóm:
        //     1. Invoice chủ của b (b.getInvoices()) — kể cả mirror cũ (data
        //        trước khi chạy script 08 migrate).
        //     2. Invoice ở booking khác nhưng ticketIds có chứa vé của b.
        //   Mỗi invoice trả về sourceBookingId = booking chủ thực sự để FE
        //   hiển thị badge "dùng chung / ké".
        List<InvoiceIO> invoices = new java.util.ArrayList<>();
        java.util.Set<Long> seenInvIds = new java.util.HashSet<>();

        for (Invoice inv : b.getInvoices()) {
            Booking owner = b;
            if (inv.getSourceInvoiceId() != null) {
                // Data cũ: mirror — lookup owner qua linkedBookings.
                owner = null;
                for (Booking o : linkedBookings) {
                    if (o == null) continue;
                    for (Invoice oi : o.getInvoices()) {
                        if (oi.getId() != null && oi.getId().equals(inv.getSourceInvoiceId())) {
                            owner = o; break;
                        }
                    }
                    if (owner != null) break;
                }
            }
            invoices.add(toInvoiceIO(inv, owner != null ? owner : b));
            seenInvIds.add(inv.getId());
        }

        // Cross invoices: invoice.booking_id khác b, nhưng có vé của b trong
        //   invoice.tickets. Fetch qua crossInvoices param (service đã query).
        if (crossInvoices != null) {
            for (Invoice inv : crossInvoices) {
                if (inv == null || seenInvIds.contains(inv.getId())) continue;
                invoices.add(toInvoiceIO(inv, inv.getBooking()));
                seenInvIds.add(inv.getId());
            }
        }


        List<LinkedBookingIO> linked = linkedBookings.stream()
                .filter(o -> o != null && !o.getId().equals(b.getId()))
                .map(o -> LinkedBookingIO.builder()
                        .id(o.getId())
                        .bookingCode(o.getBookingCode())
                        .build())
                .toList();

        boolean isOwner = b.getInvoiceGroupId() != null && b.getInvoiceGroupId().equals(b.getId());

        return BookingIO.builder()
                .id(b.getId())
                .kind(b.getKind())
                .airlineCode(b.getAirlineCode())
                .bookingCode(b.getBookingCode())
                .routeStr(b.getRouteStr())
                .currency(b.getCurrency())
                .exchangeRate(b.getExchangeRate())
                .note(b.getNote())
                .referrerName(b.getReferrerName())
                .saleDate(b.getSaleDate())
                .sharedTicketFace(b.isSharedFace())
                .bookingFace(bookingFace)
                .bookingFaces(bookingFaces)
                .paymentStatus(b.getPaymentStatus())
                .paidAmount(b.getPaidAmount())
                .refundedPaid(b.getRefundedPaid())
                .airlineRefunded(ra.all())
                .partiallyRefunded(ra.partial())
                .refundMoneyBack(ra.moneyBack())
                .customerRefunded(ra.customer())
                .refundRecordUrl(urlOf(b.getRefundRecordFile()))
                .refundRecordUrls(ra.records())
                .refundProofUrls(ra.proofs())
                .refundedAt(b.getRefundedAt())
                .refundNote(b.getRefundNote())
                .createdAt(b.getCreatedAt())
                .updatedAt(b.getUpdatedAt())
                .segments(mapList(b.getSegments(), VmbMapper::toSegmentIO))
                .tickets(tickets)
                .invoices(invoices)
                .bookingProofs(mapList(b.getBookingProofs(), VmbMapper::toBookingProofIO))
                .invoiceGroupId(b.getInvoiceGroupId())
                .isInvoiceGroupOwner(isOwner)
                .ownerBookingCode(ownerBookingCode)
                .linkedBookings(linked)
                .linkedForeignTickets(collectLinkedForeignTickets(b, linkedBookings, isOwner))
                .build();
    }

    /** 2026-11-12: Vé các booking member đã link sang b (khi b là chủ). */
    private static List<java.util.Map<String, Object>> collectLinkedForeignTickets(
            Booking b, List<Booking> linkedBookings, boolean isOwner) {
        if (!isOwner) return java.util.Collections.emptyList();
        List<java.util.Map<String, Object>> out = new java.util.ArrayList<>();
        for (Booking m : linkedBookings) {
            if (m == null || m.getId() == null || m.getId().equals(b.getId())) continue;
            for (Ticket t : m.getTickets()) {
                if (t.getLinkedBookingId() == null) continue;
                if (!t.getLinkedBookingId().equals(b.getId())) continue;
                java.util.Map<String, Object> row = new java.util.LinkedHashMap<>();
                row.put("id", t.getId());
                row.put("passengerName", t.getPassengerName());
                row.put("ticketNumber", t.getTicketNumber());
                row.put("bookingId", m.getId());
                row.put("bookingCode", m.getBookingCode());
                out.add(row);
            }
        }
        return out;
    }

    /**
     * ── 2026-11-17: Mapper COMPACT cho tab Customers ───────────────────────
     * Bỏ hết phần nặng/không cần: mặt vé (ticketFace), file bằng chứng, URL
     * file hóa đơn, tính lại grandTotal, ticketPreviews, linkedBookings.
     * Chỉ giữ dữ liệu tổng hợp theo công ty cần dùng:
     * tickets (giá + fees), invoices (ticketIds + số HĐ + trạng thái), segments.
     */
    public static BookingIO toBookingIOCompact(Booking b) {
        return toBookingIOCompact(b, null);
    }

    public static BookingIO toBookingIOCompact(Booking b, List<Invoice> crossInvoices) {
        List<TicketIO> tickets = b.getTickets().stream()
                .map(VmbMapper::toTicketIOCompact)
                .toList();
        List<InvoiceIO> invoices = new java.util.ArrayList<>();
        java.util.Set<Long> seenInvIds = new java.util.HashSet<>();
        for (Invoice inv : b.getInvoices()) {
            invoices.add(toInvoiceIOCompact(inv, b));
            seenInvIds.add(inv.getId());
        }
        if (crossInvoices != null) {
            for (Invoice inv : crossInvoices) {
                if (inv == null || seenInvIds.contains(inv.getId())) continue;
                invoices.add(toInvoiceIOCompact(inv, inv.getBooking()));
                seenInvIds.add(inv.getId());
            }
        }
        RefundAgg ra = refundAgg(b);
        return BookingIO.builder()
                .id(b.getId())
                .kind(b.getKind())
                .airlineCode(b.getAirlineCode())
                .bookingCode(b.getBookingCode())
                .routeStr(b.getRouteStr())
                .currency(b.getCurrency())
                .exchangeRate(b.getExchangeRate())
                .saleDate(b.getSaleDate())
                .paymentStatus(b.getPaymentStatus())
                .paidAmount(b.getPaidAmount())
                .refundedPaid(b.getRefundedPaid())
                .airlineRefunded(ra.all())
                .partiallyRefunded(ra.partial())
                .refundMoneyBack(ra.moneyBack())
                .customerRefunded(ra.customer())
                .refundRecordUrl(urlOf(b.getRefundRecordFile()))
                .refundRecordUrls(ra.records())
                .refundProofUrls(ra.proofs())
                .refundedAt(b.getRefundedAt())
                .refundNote(b.getRefundNote())
                .segments(mapList(b.getSegments(), VmbMapper::toSegmentIO))
                .tickets(tickets)
                .invoices(invoices)
                .build();
    }

    private static TicketIO toTicketIOCompact(Ticket t) {
        return TicketIO.builder()
                .id(t.getId())
                .linkedBookingId(t.getLinkedBookingId())
                .passengerName(t.getPassengerName())
                .companyId(t.getCompanyId())
                .ticketNumber(t.getTicketNumber())
                .basePrice(t.getBasePrice())
                .collectionFee(t.getCollectionFee())
                .issuanceFee(t.getIssuanceFee())
                .hnhFee(t.getHnhFee())
                .commission(t.getCommission())
                .commissionAmount(t.getCommissionAmount())
                .costAmount(t.getCostAmount())                 // 2026-11-17
                .paidStatus(t.getPaidStatus())
                .fees(mapList(t.getFees(), VmbMapper::toTicketFeeIO))
                // 2026-12-09: trạng thái hủy cấp vé (list dùng compact nên cần ở đây)
                .airlineRefunded(ticketRefunded(t))
                .refundMoneyBack(ticketMoneyBack(t))
                .customerRefunded(ticketCustomerRefunded(t))
                .refundNote(ticketRefundNote(t))
                .refundedAt(ticketRefundedAt(t))
                .refundRecordUrls(ticketRecordUrls(t))
                .refundProofUrls(ticketProofUrls(t))
                .build();
    }

    private static InvoiceIO toInvoiceIOCompact(Invoice inv, Booking ownerBooking) {
        List<Long> ticketIds = inv.getTickets() == null
                ? List.of()
                : inv.getTickets().stream().map(Ticket::getId).sorted().toList();
        return InvoiceIO.builder()
                .id(inv.getId())
                .ticketIds(ticketIds)
                .status(inv.getStatus())
                .invoiceNumbers(inv.getInvoiceNumbers())
                .paymentStatus(inv.getPaymentStatus())
                .paidAmount(inv.getPaidAmount())
                .issuedDate(inv.getIssuedDate())
                .createdAt(inv.getCreatedAt())
                .updatedAt(inv.getUpdatedAt())
                .sourceBookingId(ownerBooking != null ? ownerBooking.getId() : null)
                .sourceBookingCode(ownerBooking != null ? ownerBooking.getBookingCode() : null)
                .build();
    }

    public static SegmentIO toSegmentIO(BookingSegment s) {
        return SegmentIO.builder()
                .id(s.getId())
                .fromCode(s.getFromCode())
                .toCode(s.getToCode())
                .departLocalMs(s.getDepartLocalMs())
                .segOrder(s.getSegOrder())
                .build();
    }

    public static TicketIO toTicketIO(Ticket t, TicketFileIO ticketFace) {
        return toTicketIO(t, ticketFace, null);
    }

    /** Overload có bookingCodeResolver cho linkedBookingId (tránh N+1). */
    public static TicketIO toTicketIO(Ticket t, TicketFileIO ticketFace,
                                      java.util.function.Function<Long, String> bookingCodeResolver) {
        return toTicketIO(t, ticketFace, bookingCodeResolver, null);
    }

    /** Overload có thêm danh sách mặt vé của chính vé đó (2026-12-02). */
    public static TicketIO toTicketIO(Ticket t, TicketFileIO ticketFace,
                                      java.util.function.Function<Long, String> bookingCodeResolver,
                                      List<TicketFileIO> ticketFaces) {
        String linkedCode = null;
        if (t.getLinkedBookingId() != null && bookingCodeResolver != null) {
            linkedCode = bookingCodeResolver.apply(t.getLinkedBookingId());
        }
        return TicketIO.builder()
                .id(t.getId())
                .passengerName(t.getPassengerName())
                .companyId(t.getCompanyId())
                .ticketNumber(t.getTicketNumber())
                .basePrice(t.getBasePrice())
                .collectionFee(t.getCollectionFee())
                .issuanceFee(t.getIssuanceFee())
                .hnhFee(t.getHnhFee())
                .commission(t.getCommission())                 // 2026-11-16
                .commissionAmount(t.getCommissionAmount())     // 2026-11-16
                .costAmount(t.getCostAmount())                 // 2026-11-17
                .paidStatus(t.getPaidStatus())
                .note(t.getNote())
                .ticketFace(ticketFace)
                .ticketFaces(ticketFaces)
                .fees(mapList(t.getFees(), VmbMapper::toTicketFeeIO))
                .passengerId(t.getPassengerId())
                .passengerDocumentType(t.getPassengerDocumentType())
                // 2026-11-20: vé được chọn làm bên mua hóa đơn (khách lẻ).
                .invoiceBuyer(t.getId() != null && t.getBooking() != null
                        && t.getId().equals(t.getBooking().getInvoiceBuyerTicketId()))
                .linkedBookingId(t.getLinkedBookingId())
                .linkedBookingCode(linkedCode)
                .linkedTicketIds(parseCsvIds(t.getLinkedTicketIds()))   // 2026-11-20
                .invoiceSplitNo(t.getInvoiceSplitNo())                   // 2026-12-03
                // 2026-12-09: trạng thái hủy cấp vé
                .airlineRefunded(ticketRefunded(t))
                .refundMoneyBack(ticketMoneyBack(t))
                .customerRefunded(ticketCustomerRefunded(t))
                .refundNote(ticketRefundNote(t))
                .refundedAt(ticketRefundedAt(t))
                .refundRecordUrls(ticketRecordUrls(t))
                .refundProofUrls(ticketProofUrls(t))
                .build();
    }

    /** 2026-11-20: "123,456" → [123L, 456L]. Null/blank → empty list. */
    public static java.util.List<Long> parseCsvIds(String csv) {
        if (csv == null || csv.isBlank()) return java.util.List.of();
        java.util.List<Long> out = new java.util.ArrayList<>();
        for (String s : csv.split(",")) {
            String v = s.trim();
            if (v.isEmpty()) continue;
            try { out.add(Long.parseLong(v)); } catch (NumberFormatException ignored) {}
        }
        return out;
    }

    /** 2026-11-20: [123L, 456L] → "123,456". Rỗng → null. */
    public static String idsToCsv(java.util.List<Long> ids) {
        if (ids == null || ids.isEmpty()) return null;
        return ids.stream()
                .filter(java.util.Objects::nonNull)
                .sorted()
                .map(String::valueOf)
                .collect(java.util.stream.Collectors.joining(","));
    }

    public static TicketFeeIO toTicketFeeIO(TicketFee f) {
        return TicketFeeIO.builder()
                .id(f.getId())
                .feeType(f.getFeeType())
                .feeTypeLabel(VmbFeeType.labelOf(f.getFeeType()))
                .amount(f.getAmount())
                .currency(f.getCurrency())
                .note(f.getNote())
                .orderIdx(f.getOrderIdx())
                .ticketNumber(f.getTicketNumber())
                .vatRate(f.getVatRate())
                .build();
    }

    public static TicketFileIO toTicketFileIO(TicketFile f) {
        return TicketFileIO.builder()
                .id(f.getId())
                .ticketId(f.getTicket() != null ? f.getTicket().getId() : null)
                .originalName(f.getOriginalName())
                .contentType(f.getContentType())
                .sizeBytes(f.getSizeBytes())
                .url(urlOf(f.getStoredName()))
                .build();
    }

    public static BookingProofIO toBookingProofIO(BookingProof p) {
        return BookingProofIO.builder()
                .id(p.getId())
                .ticketId(p.getTicket() != null ? p.getTicket().getId() : null)
                .originalName(p.getOriginalName())
                .contentType(p.getContentType())
                .sizeBytes(p.getSizeBytes())
                .url(urlOf(p.getStoredName()))
                .createdAt(p.getCreatedAt())
                .build();
    }

    public static InvoiceIO toInvoiceIO(Invoice inv) {
        return toInvoiceIO(inv, inv == null ? null : inv.getBooking());
    }

    /**
     * ── 2026-10-16 ────────────────────────────────────
     * Overload chỉ định owner booking: khi gọi từ booking B mà hóa đơn thuộc
     * A, truyền ownerBooking = A để FE biết nguồn gốc.
     */
    public static InvoiceIO toInvoiceIO(Invoice inv, Booking ownerBooking) {
        // Empty ticket set = chung cả booking. Trả về [] (không null) cho FE
        // dễ xử lý.
        List<Long> ticketIds = inv.getTickets() == null
                ? List.of()
                : inv.getTickets().stream().map(Ticket::getId).sorted().toList();

        // 2026-11-12: Thông tin gọn cho FE hiển thị (vé có thể thuộc booking khác)
        List<java.util.Map<String, Object>> ticketPreviews = new java.util.ArrayList<>();
        if (inv.getTickets() != null) {
            for (Ticket t : inv.getTickets()) {
                java.util.Map<String, Object> m = new java.util.LinkedHashMap<>();
                m.put("id", t.getId());
                m.put("passengerName", t.getPassengerName());
                m.put("ticketNumber", t.getTicketNumber());
                Booking tb = t.getBooking();
                m.put("bookingId", tb != null ? tb.getId() : null);
                m.put("bookingCode", tb != null ? tb.getBookingCode() : null);
                ticketPreviews.add(m);
            }
            ticketPreviews.sort((a, b) -> Long.compare((Long) a.get("id"), (Long) b.get("id")));
        }

        // 2026-10-12: Tính grandTotal on-the-fly để FE không phải tự tính lại
        //   với logic multi-currency.
        String bookingCur = inv.getBooking().getCurrency() == null ? "VND" : inv.getBooking().getCurrency();
        double gt = invoiceGrandTotal(inv, bookingCur);
        String grandTotal = fmtMoney(gt, bookingCur);
        // 2026-11-12: KHÔNG kèm đơn vị ở grandTotal để parseAmount ở FE còn
        //   hoạt động. FE ghép đơn vị khi render (có booking.currency sẵn).

        return InvoiceIO.builder()
                .id(inv.getId())
                .ticketIds(ticketIds)
                .status(inv.getStatus())
                .note(inv.getNote())
                .invoiceNumbers(inv.getInvoiceNumbers())
                .draftUrl(urlOf(inv.getDraftFile()))
                .draftOriginal(inv.getDraftOriginal())
                .issuedUrl(urlOf(inv.getIssuedFile()))
                .issuedOriginal(inv.getIssuedOriginal())
                .adjustmentUrl(urlOf(inv.getAdjustmentFile()))
                .adjustmentOriginal(inv.getAdjustmentOriginal())
                .adjustmentRecordUrl(urlOf(inv.getAdjustmentRecordFile()))
                .adjustmentRecordOriginal(inv.getAdjustmentRecordOriginal())
                .paymentStatus(inv.getPaymentStatus())
                .paidAmount(inv.getPaidAmount())
                .grandTotal(grandTotal)
                .issuedDate(inv.getIssuedDate())
                .sourceBookingId(ownerBooking != null ? ownerBooking.getId() : null)
                .sourceBookingCode(ownerBooking != null ? ownerBooking.getBookingCode() : null)
                .createdAt(inv.getCreatedAt())
                .updatedAt(inv.getUpdatedAt())
                .ticketPreviews(ticketPreviews)
                .build();
    }

    // ── 2026-10-12 helpers (duplicate nhỏ của PaymentService) ──

    private static double invoiceGrandTotal(Invoice inv, String bookingCur) {
        if (inv == null) return 0;
        double rate = parseMoney(inv.getBooking().getExchangeRate());
        java.util.Collection<Ticket> tickets =
                (inv.getTickets() == null || inv.getTickets().isEmpty())
                        ? inv.getBooking().getTickets()
                        : inv.getTickets();
        if (tickets == null) return 0;
        double sum = 0;
        for (Ticket t : tickets) {
            sum += parseMoney(t.getBasePrice())
                    + parseMoney(t.getCollectionFee())
                    + parseMoney(t.getIssuanceFee());
            // 2026-11-07: hnh_fee luôn VND — quy đổi nếu booking.currency = USD
            double hnh = parseMoney(t.getHnhFee());
            if (hnh != 0) {
                if ("USD".equalsIgnoreCase(bookingCur)) {
                    if (rate > 0) sum += hnh / rate;
                } else {
                    sum += hnh;
                }
            }
            for (TicketFee f : t.getFees()) {
                double amt = parseMoney(f.getAmount());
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

    private static String fmtMoney(double v, String currency) {
        int digits = "USD".equals(currency) ? 2 : 0;
        String abs = String.format(java.util.Locale.US, "%." + digits + "f", Math.abs(v));
        String[] parts = abs.split("\\.");
        String whole = parts[0].replaceAll("\\B(?=(\\d{3})+(?!\\d))", ".");
        String body = parts.length > 1 ? whole + "," + parts[1] : whole;
        return v < 0 ? "-" + body : body;
    }

    // ── PASSENGER ────────────────────────────────────────────

    public static PassengerIO toPassengerIO(Passenger p) {
        List<PassengerDocumentIO> docs = mapList(p.getDocuments(), VmbMapper::toPassengerDocumentIO);

        String nearest = null;
        for (PassengerDocumentIO d : docs) {
            String exp = d.getExpiryDate();
            if (exp == null || exp.isBlank()) continue;
            if (nearest == null || exp.compareTo(nearest) < 0) nearest = exp;
        }

        return PassengerIO.builder()
                .id(p.getId())
                .companyId(p.getCompany() != null ? p.getCompany().getId()   : null)
                .companyName(p.getCompany() != null ? p.getCompany().getName() : null)
                .fullName(p.getFullName())
                .dob(p.getDob())
                .gender(p.getGender())
                .referrerName(p.getReferrerName())
                .documents(docs)
                .nearestExpiry(nearest)
                .createdAt(p.getCreatedAt())
                .updatedAt(p.getUpdatedAt())
                .membershipCount(p.getMembershipCards() != null ? p.getMembershipCards().size() : 0)
                .build();
    }

    public static PassengerDocumentIO toPassengerDocumentIO(PassengerDocument d) {
        return PassengerDocumentIO.builder()
                .id(d.getId())
                .passengerId(d.getPassenger() != null ? d.getPassenger().getId() : null)
                .type(d.getType())
                .docNumber(d.getDocNumber())
                .nationality(d.getNationality())
                .issueDate(d.getIssueDate())
                .expiryDate(d.getExpiryDate())
                .fileUrl(urlOf(d.getStoredFile()))
                .fileOriginal(d.getOriginalFile())
                .createdAt(d.getCreatedAt())
                .updatedAt(d.getUpdatedAt())
                .build();
    }

    public static CompanyIO toCompanyIO(Company c) {
        return CompanyIO.builder()
                .id(c.getId())
                .name(c.getName())
                .build();
    }

    public static MembershipCardIO toMembershipIO(MembershipCard m) {
        return MembershipCardIO.builder()
                .id(m.getId())
                .passengerName(m.getPassengerName())
                .cardNumber(m.getCardNumber())
                .airlineCode(m.getAirlineCode())
                .createdAt(m.getCreatedAt())
                .updatedAt(m.getUpdatedAt())
                .build();
    }

    // ── LOOKUP ───────────────────────────────────────────────

    public static LookupIO toLookupIO(LookupEntry e) {
        return LookupIO.builder()
                .id(e.getId())
                .type(e.getType())
                .keyword(e.getKeyword())
                .details(e.getDetails())
                .loginUrl(e.getLoginUrl())
                .loginUsername(e.getLoginUsername())
                .agencyCode(e.getAgencyCode())
                .passwordMasked((e.getPasswordEnc() != null && !e.getPasswordEnc().isBlank()) ? "••••••••" : null)
                .createdAt(e.getCreatedAt())
                .updatedAt(e.getUpdatedAt())
                .build();
    }

    private static <T, R> List<R> mapList(List<T> src, java.util.function.Function<T, R> fn) {
        if (src == null) return List.of();
        return src.stream().map(fn).toList();
    }
}