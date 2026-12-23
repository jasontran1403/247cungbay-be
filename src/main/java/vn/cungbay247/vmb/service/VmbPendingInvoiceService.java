package vn.cungbay247.vmb.service;

import vn.cungbay247.tools.ToolsException;
import vn.cungbay247.vmb.dto.VmbInvoiceDraft;
import vn.cungbay247.vmb.entity.Booking;
import vn.cungbay247.vmb.entity.Invoice;
import vn.cungbay247.vmb.entity.Ticket;
import vn.cungbay247.vmb.entity.VmbPendingInvoice;
import vn.cungbay247.vmb.repository.BookingRepository;
import vn.cungbay247.vmb.repository.VmbPendingInvoiceRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Log4j2
public class VmbPendingInvoiceService {

    public static final String STATUS_PENDING = "PENDING";
    public static final String STATUS_ISSUED  = "ISSUED";

    private final VmbPendingInvoiceRepository repo;
    private final VmbInvoiceDraftService draftService;
    private final VmbVinvoiceService vinvoiceService;
    private final VmbVinvoiceProperties cfg;
    private final BookingRepository bookingRepository;
    private final BookingService bookingService;

    @Transactional
    public Map<String, Object> push(Long bookingId, String kind, Long anchorTicketId) {
        if (!vinvoiceService.isConfigured()) {
            throw new ToolsException("Chưa cấu hình tài khoản VinVoice Viettel.");
        }
        VmbInvoiceDraft draft = draftService.build(kind, bookingId, anchorTicketId);

        long now = System.currentTimeMillis();
        VmbPendingInvoice rec = repo.findUnit(bookingId, kind, anchorTicketId).orElse(null);

        String txUuid;
        if (rec != null && !STATUS_ISSUED.equals(rec.getStatus())
                && rec.getTransactionUuid() != null && !rec.getTransactionUuid().isBlank()) {
            txUuid = rec.getTransactionUuid();
        } else {
            txUuid = UUID.randomUUID().toString();
        }

        String reservationCode = vinvoiceService.createPendingInvoice(draft, txUuid);

        if (rec == null) {
            rec = VmbPendingInvoice.builder()
                    .bookingId(bookingId)
                    .kind(kind)
                    .anchorTicketId(anchorTicketId)
                    .createdAt(now)
                    .build();
        }
        rec.setTransactionUuid(txUuid);
        rec.setReservationCode(reservationCode);
        rec.setTemplateCode(cfg.getTemplateCode());
        rec.setInvoiceSeries(cfg.getInvoiceSeries());
        rec.setStatus(STATUS_PENDING);
        rec.setInvoiceNo(null);
        rec.setIssuedDate(null);
        rec.setUpdatedAt(now);
        repo.save(rec);

        log.info("[VMB] pending push booking={} kind={} tx={} reservation={}",
                bookingId, kind, txUuid, reservationCode);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("reservationCode", reservationCode);
        out.put("transactionUuid", txUuid);
        return out;
    }

    @Transactional
    public Map<String, Object> check(Long bookingId, String kind, Long anchorTicketId) {
        Map<String, Object> out = new LinkedHashMap<>();

        VmbPendingInvoice rec = repo.findUnit(bookingId, kind, anchorTicketId).orElse(null);
        if (rec == null) {
            out.put("mode", "NONE");
            out.put("error", "Chưa đẩy hóa đơn nháp nào cho đơn vị này. "
                    + "Hãy bấm \"Tạo hóa đơn chưa phát hành\" trước khi kiểm tra.");
            return out;
        }
        if (!vinvoiceService.isConfigured()) {
            out.put("mode", "ERROR");
            out.put("error", "Chưa cấu hình tài khoản VinVoice Viettel.");
            return out;
        }

        VmbVinvoiceService.IssuedInfo info = vinvoiceService.findIssuedByTransactionUuid(rec.getTransactionUuid());

        if (info != null && info.invoiceNo() != null && !info.invoiceNo().isBlank()) {
            rec.setStatus(STATUS_ISSUED);
            rec.setInvoiceNo(info.invoiceNo());
            rec.setIssuedDate(info.issueDate());

            String number = extractInvoiceNumber(info.invoiceNo(), rec.getInvoiceSeries());

            String pdfBase64 = null;
            try {
                pdfBase64 = vinvoiceService.getIssuedPdfBase64(info.invoiceNo(), rec.getTemplateCode());
            } catch (ToolsException pe) {
                out.put("pdfError", pe.getMessage());
            }

            if (pdfBase64 == null || pdfBase64.isBlank()) {
                rec.setUpdatedAt(System.currentTimeMillis());
                repo.save(rec);
                out.put("mode", "ISSUED");
                out.put("invoiceNo", info.invoiceNo());
                out.put("issueDate", info.issueDate());
                out.put("reservationCode", rec.getReservationCode());
                out.put("persistError", "Đã phát hành nhưng chưa lấy được file hóa đơn từ VinVoice để lưu — bấm Kiểm tra lại.");
                return out;
            }

            Booking b = bookingRepository.findById(bookingId)
                    .orElseThrow(() -> new ToolsException("Không tìm thấy booking để lưu hóa đơn."));
            List<Long> ticketIds = draftService.ticketsFor(kind, b, anchorTicketId).stream()
                    .map(Ticket::getId).collect(Collectors.toList());

            MultipartFile issuedFile = new BytesMultipartFile(
                    Base64.getMimeDecoder().decode(pdfBase64), "HD-" + number + ".pdf", "application/pdf");

            if (rec.getIssuedInvoiceId() != null) {
                bookingService.updateInvoice(rec.getIssuedInvoiceId(), ticketIds, "ISSUED", null,
                        number, info.issueDate(), null, issuedFile, null, null);
            } else {
                Invoice saved = bookingService.createInvoice(bookingId, ticketIds, "ISSUED", null,
                        number, info.issueDate(), null, issuedFile, null, null);
                rec.setIssuedInvoiceId(saved.getId());
            }

            rec.setUpdatedAt(System.currentTimeMillis());
            repo.save(rec);

            log.info("[VMB] check issued booking={} kind={} invoiceNo={} number={} issuedDate={} invoiceId={}",
                    bookingId, kind, info.invoiceNo(), number, info.issueDate(), rec.getIssuedInvoiceId());

            out.put("mode", "ISSUED");
            out.put("invoiceNo", info.invoiceNo());
            out.put("issueDate", info.issueDate());
            out.put("reservationCode", rec.getReservationCode());
            out.put("pdfBase64", pdfBase64);
            return out;
        }

        out.put("mode", "PENDING");
        out.put("reservationCode", rec.getReservationCode());
        try {
            VmbInvoiceDraft draft = draftService.build(kind, bookingId, anchorTicketId);
            out.put("pdfBase64", vinvoiceService.createDraftPdfBase64(draft));
        } catch (ToolsException pe) {
            out.put("pdfError", pe.getMessage());
        }
        return out;
    }

    private static final Pattern TRAILING_DIGITS = Pattern.compile("(\\d+)$");

    private String extractInvoiceNumber(String fullNo, String series) {
        if (fullNo == null) return null;
        String s = fullNo.trim();
        if (series != null && !series.isBlank() && s.startsWith(series)) {
            String rest = s.substring(series.length());
            return rest.isBlank() ? s : rest;
        }
        Matcher m = TRAILING_DIGITS.matcher(s);
        return m.find() ? m.group(1) : s;
    }

    private static final class BytesMultipartFile implements MultipartFile {
        private final byte[] data;
        private final String originalName;
        private final String contentType;

        BytesMultipartFile(byte[] data, String originalName, String contentType) {
            this.data = data != null ? data : new byte[0];
            this.originalName = originalName;
            this.contentType = contentType;
        }

        @Override public String getName() { return "file"; }
        @Override public String getOriginalFilename() { return originalName; }
        @Override public String getContentType() { return contentType; }
        @Override public boolean isEmpty() { return data.length == 0; }
        @Override public long getSize() { return data.length; }
        @Override public byte[] getBytes() { return data; }
        @Override public java.io.InputStream getInputStream() { return new java.io.ByteArrayInputStream(data); }
        @Override public void transferTo(java.io.File dest) throws java.io.IOException {
            java.nio.file.Files.write(dest.toPath(), data);
        }
    }
}