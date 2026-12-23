package vn.cungbay247.vmb.service;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import vn.cungbay247.tools.ToolsException;
import vn.cungbay247.vmb.dto.VmbInvoiceDraft;
import vn.cungbay247.vmb.dto.VmbInvoiceDraft.Item;
import vn.cungbay247.vmb.dto.VmbInvoiceDraft.Party;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.http.*;
import org.springframework.stereotype.Service;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestTemplate;

import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * ── 2026-11-15 (v2) ─────────────────────────────────────────────────────
 * Lấy BẢN THỂ HIỆN HÓA ĐƠN NHÁP thật từ VinVoice Viettel.
 *
 * ⚠ Copy ĐÚNG cách package {@code einvoice} đang chạy (đã kiểm chứng):
 *   - Endpoint preview: {baseUrl}/InvoiceAPI/InvoiceUtilsWS/createInvoiceDraftPreview/{MST}
 *   - Auth: BASIC (base64 username:password) — KHÔNG dùng /auth/login + Bearer.
 *   - Response: JSON có field {@code fileToBytes} = base64 PDF.
 *
 * Request bám theo generalInvoiceInfo / buyerInfo / payments / itemInfo /
 * taxBreakdowns / summarizeInfo. Thuế: 0/8 theo %, KCT (thu hộ) = -1.
 */
@Service
@RequiredArgsConstructor
@Log4j2
public class VmbVinvoiceService {

    private final VmbVinvoiceProperties cfg;
    private final RestTemplate rt = new RestTemplate();
    // NON_NULL: KHÔNG serialize field null (Viettel báo JSON_PARSE_ERROR nếu gửi null).
    private final ObjectMapper om = new ObjectMapper()
            .setSerializationInclusion(JsonInclude.Include.NON_NULL);

    public boolean isConfigured() { return cfg.isConfigured(); }

    /**
     * Đẩy hóa đơn lên tab "Hóa đơn chưa phát hành" trên vinvoice.viettel.vn
     * (tạo nháp THẬT bên Viettel, hiện ra ở Quản lý phát hành → Hóa đơn nháp).
     *
     * KHÔNG cần USB token — chỉ cần Basic auth.
     * Khác createInvoiceDraftPreview (chỉ render PDF, không lưu).
     *
     * Trả về reservationCode (hoặc invoiceNo nếu Viettel trả) để FE hiển thị
     * cho user biết đã push thành công.
     */
    public String createPendingInvoice(VmbInvoiceDraft draft, String transactionUuid) {
        if (!cfg.isConfigured()) {
            throw new ToolsException("Chưa cấu hình tài khoản VinVoice Viettel.");
        }
        Party buyerChk = draft.getBuyer();
        if (buyerChk != null && !buyerChk.isCompany()
                && (buyerChk.getDocumentNumber() == null || buyerChk.getDocumentNumber().isBlank())) {
            throw new ToolsException("Không tạo được hóa đơn: khách lẻ thiếu CCCD/Hộ chiếu.");
        }
        String url = trimRight(cfg.getBaseUrl())
                + "/InvoiceAPI/InvoiceWS/createOrUpdateInvoiceDraft/"
                + cfg.getSupplierTaxCode();
        try {
            String json = om.writeValueAsString(buildRequest(draft, transactionUuid));
            ResponseEntity<String> res = rt.exchange(
                    url, HttpMethod.POST, new HttpEntity<>(json, basicHeaders()), String.class);
            String body = res.getBody();
            if (body == null || body.isBlank()) {
                throw new ToolsException("VinVoice trả về rỗng khi đẩy hóa đơn.");
            }
            JsonNode node = om.readTree(body);

            // Fail nếu errorCode không phải 200/null
            if (node.has("errorCode") && !node.get("errorCode").isNull()) {
                String ec = node.get("errorCode").asText();
                if (!"200".equals(ec) && !ec.isBlank()) {
                    String desc = node.has("description") && !node.get("description").isNull()
                            ? node.get("description").asText() : body;
                    throw new ToolsException("VinVoice từ chối: " + desc);
                }
            }

            // Lấy reservationCode / invoiceNo để báo cho user
            JsonNode result = node.get("result");
            String reservationCode = null;
            String invoiceNo = null;
            if (result != null) {
                if (result.has("reservationCode") && !result.get("reservationCode").isNull())
                    reservationCode = result.get("reservationCode").asText();
                if (result.has("invoiceNo") && !result.get("invoiceNo").isNull())
                    invoiceNo = result.get("invoiceNo").asText();
            }
            log.info("[VMB] createOrUpdateInvoiceDraft ok — reservation={} invoiceNo={}",
                    reservationCode, invoiceNo);
            return reservationCode != null ? reservationCode
                    : (invoiceNo != null ? invoiceNo : "OK");

        } catch (ToolsException e) {
            throw e;
        } catch (org.springframework.web.client.HttpStatusCodeException e) {
            log.error("[VMB] createOrUpdateInvoiceDraft {} -> {} body={}",
                    url, e.getStatusCode(), e.getResponseBodyAsString());
            throw new ToolsException("VinVoice " + e.getStatusCode().value() + ": "
                    + e.getResponseBodyAsString());
        } catch (Exception e) {
            log.error("[VMB] createOrUpdateInvoiceDraft url={}", url, e);
            throw new ToolsException("Gọi VinVoice thất bại: " + e.getMessage());
        }
    }

    /** Tạo bản xem trước hóa đơn nháp → base64 PDF. */
    public String createDraftPdfBase64(VmbInvoiceDraft draft) {
        if (!cfg.isConfigured()) {
            throw new ToolsException("Chưa cấu hình tài khoản VinVoice Viettel.");
        }
        // Khách lẻ bắt buộc có CCCD/Hộ chiếu của người đầu tiên trong booking.
        Party buyerChk = draft.getBuyer();
        if (buyerChk != null && !buyerChk.isCompany()
                && (buyerChk.getDocumentNumber() == null || buyerChk.getDocumentNumber().isBlank())) {
            throw new ToolsException("Không tạo được hóa đơn: khách lẻ thiếu CCCD/Hộ chiếu.");
        }
        String url = trimRight(cfg.getBaseUrl())
                + "/InvoiceAPI/InvoiceUtilsWS/createInvoiceDraftPreview/"
                + cfg.getSupplierTaxCode();
        try {
            // Serialize bằng ObjectMapper NON_NULL (RestTemplate mặc định GIỮ null).
            String json = om.writeValueAsString(buildRequest(draft, null));
            ResponseEntity<String> res = rt.exchange(
                    url, HttpMethod.POST, new HttpEntity<>(json, basicHeaders()), String.class);
            String body = res.getBody();
            if (body == null || body.isBlank()) {
                throw new ToolsException("VinVoice trả về rỗng khi tạo hóa đơn nháp.");
            }
            JsonNode node = om.readTree(body);
            if (node.has("fileToBytes") && !node.get("fileToBytes").isNull()) {
                return node.get("fileToBytes").asText();
            }
            // Không có fileToBytes → có thể là body lỗi.
            throw new ToolsException("VinVoice không trả fileToBytes: " + body);
        } catch (ToolsException e) {
            throw e;
        } catch (org.springframework.web.client.HttpStatusCodeException e) {
            log.error("[VMB] createInvoiceDraftPreview {} -> {} body={}",
                    url, e.getStatusCode(), e.getResponseBodyAsString());
            throw new ToolsException("VinVoice " + e.getStatusCode().value() + ": "
                    + e.getResponseBodyAsString());
        } catch (Exception e) {
            log.error("[VMB] createInvoiceDraftPreview url={}", url, e);
            throw new ToolsException("Gọi VinVoice thất bại: " + e.getMessage());
        }
    }

    public IssuedInfo findIssuedByTransactionUuid(String transactionUuid) {
        if (!cfg.isConfigured()) {
            throw new ToolsException("Chưa cấu hình tài khoản VinVoice Viettel.");
        }
        if (transactionUuid == null || transactionUuid.isBlank()) {
            return null;
        }
        String url = trimRight(cfg.getBaseUrl())
                + "/InvoiceAPI/InvoiceWS/searchInvoiceByTransactionUuid";
        try {
            MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
            form.add("supplierTaxCode", cfg.getSupplierTaxCode());
            form.add("transactionUuid", transactionUuid);
            ResponseEntity<String> res = rt.exchange(
                    url, HttpMethod.POST, new HttpEntity<>(form, formHeaders()), String.class);
            String body = res.getBody();
            log.info("[VMB] searchInvoiceByTransactionUuid tx={} raw={}", transactionUuid, body);
            if (body == null || body.isBlank()) {
                return null;
            }
            JsonNode node = om.readTree(body);
            JsonNode result = node.get("result");
            if (result == null || !result.isArray() || result.isEmpty()) {
                return null;
            }
            for (JsonNode item : result) {
                String status = text(item, "status");
                if (isDraftStatus(status)) continue;
                String invoiceNo = text(item, "invoiceNo");
                if (invoiceNo == null || invoiceNo.isBlank()) continue;
                Long issueDate = item.has("issueDate") && !item.get("issueDate").isNull()
                        ? item.get("issueDate").asLong() : null;
                log.info("[VMB] searchInvoiceByTransactionUuid tx={} -> ISSUED invoiceNo={} issueDate={} status={}",
                        transactionUuid, invoiceNo, issueDate, status);
                return new IssuedInfo(invoiceNo, issueDate, status);
            }
            return null;
        } catch (org.springframework.web.client.HttpStatusCodeException e) {
            log.error("[VMB] searchInvoiceByTransactionUuid {} -> {} body={}",
                    url, e.getStatusCode(), e.getResponseBodyAsString());
            throw new ToolsException("VinVoice " + e.getStatusCode().value() + ": "
                    + e.getResponseBodyAsString());
        } catch (ToolsException e) {
            throw e;
        } catch (Exception e) {
            log.error("[VMB] searchInvoiceByTransactionUuid url={}", url, e);
            throw new ToolsException("Tra cứu VinVoice thất bại: " + e.getMessage());
        }
    }

    public String getIssuedPdfBase64(String invoiceNo, String templateCode) {
        if (!cfg.isConfigured()) {
            throw new ToolsException("Chưa cấu hình tài khoản VinVoice Viettel.");
        }
        if (invoiceNo == null || invoiceNo.isBlank()) {
            throw new ToolsException("Thiếu số hóa đơn để lấy file.");
        }
        String url = trimRight(cfg.getBaseUrl())
                + "/InvoiceAPI/InvoiceUtilsWS/getInvoiceRepresentationFile";
        try {
            Map<String, Object> req = new LinkedHashMap<>();
            req.put("supplierTaxCode", cfg.getSupplierTaxCode());
            req.put("invoiceNo", invoiceNo);
            req.put("templateCode", templateCode != null && !templateCode.isBlank()
                    ? templateCode : cfg.getTemplateCode());
            req.put("fileType", "PDF");
            String json = om.writeValueAsString(req);
            ResponseEntity<String> res = rt.exchange(
                    url, HttpMethod.POST, new HttpEntity<>(json, basicHeaders()), String.class);
            String body = res.getBody();
            if (body == null || body.isBlank()) {
                throw new ToolsException("VinVoice trả về rỗng khi lấy file hóa đơn.");
            }
            JsonNode node = om.readTree(body);
            if (node.has("fileToBytes") && !node.get("fileToBytes").isNull()) {
                return node.get("fileToBytes").asText();
            }
            throw new ToolsException("VinVoice không trả fileToBytes: " + body);
        } catch (ToolsException e) {
            throw e;
        } catch (org.springframework.web.client.HttpStatusCodeException e) {
            log.error("[VMB] getInvoiceRepresentationFile {} -> {} body={}",
                    url, e.getStatusCode(), e.getResponseBodyAsString());
            throw new ToolsException("VinVoice " + e.getStatusCode().value() + ": "
                    + e.getResponseBodyAsString());
        } catch (Exception e) {
            log.error("[VMB] getInvoiceRepresentationFile url={}", url, e);
            throw new ToolsException("Lấy file hóa đơn thất bại: " + e.getMessage());
        }
    }

    public record IssuedInfo(String invoiceNo, Long issueDate, String status) {}

    private static String text(JsonNode node, String field) {
        JsonNode v = node.get(field);
        return v == null || v.isNull() ? null : v.asText();
    }

    private static boolean isDraftStatus(String status) {
        if (status == null || status.isBlank()) return false;
        String norm = java.text.Normalizer.normalize(status, java.text.Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "")
                .toLowerCase();
        return norm.contains("nhap");
    }

    private HttpHeaders formHeaders() {
        HttpHeaders h = new HttpHeaders();
        h.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
        String creds = cfg.getUsername() + ":" + cfg.getPassword();
        h.set(HttpHeaders.AUTHORIZATION, "Basic "
                + Base64.getEncoder().encodeToString(creds.getBytes(StandardCharsets.UTF_8)));
        return h;
    }

    /** Basic auth (username:password) + JSON — giống Postman/einvoice. */
    private HttpHeaders basicHeaders() {
        HttpHeaders h = new HttpHeaders();
        h.setContentType(MediaType.APPLICATION_JSON);
        String creds = cfg.getUsername() + ":" + cfg.getPassword();
        h.set(HttpHeaders.AUTHORIZATION, "Basic "
                + Base64.getEncoder().encodeToString(creds.getBytes(StandardCharsets.UTF_8)));
        return h;
    }

    // ── Dựng request createInvoiceDraftPreview từ draft đã suy ra ──────────

    private Map<String, Object> buildRequest(VmbInvoiceDraft d, String transactionUuid) {
        Map<String, Object> req = new LinkedHashMap<>();

        Map<String, Object> gen = new LinkedHashMap<>();
        gen.put("invoiceType", cfg.getInvoiceType());
        gen.put("templateCode", cfg.getTemplateCode());
        gen.put("invoiceSeries", cfg.getInvoiceSeries());
        gen.put("currencyCode", "VND");
        gen.put("exchangeRate", 1);
        gen.put("adjustmentType", "1");
        gen.put("paymentStatus", true);
        gen.put("cusGetInvoiceRight", true);
        if (transactionUuid != null && !transactionUuid.isBlank()) {
            gen.put("transactionUuid", transactionUuid);
        }
        req.put("generalInvoiceInfo", gen);

        Party b = d.getBuyer() == null ? Party.builder().build() : d.getBuyer();
        Map<String, Object> buyer = new LinkedHashMap<>();
        if (b.isCompany()) {
            buyer.put("buyerName", "");              // công ty: họ tên người mua BỎ TRỐNG
            buyer.put("buyerLegalName", nv(b.getName()));
            buyer.put("buyerTaxCode", nv(b.getTaxId()));
        } else {
            buyer.put("buyerName", nv(b.getPersonName()));
            // Khách lẻ: giấy tờ (CCCD=2 / Hộ chiếu=3) nếu có.
            if (b.getDocumentNumber() != null && !b.getDocumentNumber().isBlank()) {
                buyer.put("buyerIdNo", b.getDocumentNumber());
                buyer.put("buyerIdType", "Hộ chiếu".equalsIgnoreCase(b.getDocumentType()) ? 3 : 2);
            }
        }
        buyer.put("buyerAddressLine", nv(b.getAddress()));
        if (b.getEmail() != null && !b.getEmail().isBlank()) buyer.put("buyerEmail", b.getEmail());
        // "0" = khách CÓ lấy hóa đơn (String, KHÔNG phải boolean).
        buyer.put("buyerNotGetInvoice", "0");
        req.put("buyerInfo", buyer);

        Map<String, Object> pay = new LinkedHashMap<>();
        pay.put("paymentMethod", "3");   // 1=TM, 2=CK, 3=TM/CK
        pay.put("paymentMethodName", d.getPaymentMethod() == null ? "TM/CK" : d.getPaymentMethod());
        req.put("payments", List.of(pay));

        List<Map<String, Object>> items = new ArrayList<>();
        Map<Integer, long[]> taxGroups = new LinkedHashMap<>();
        for (Item it : d.getItems()) {
            int ratePct = parseRate(it.getVatRateText());
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("lineNumber", it.getNo());
            m.put("selection", 1);
            m.put("itemName", it.getName());
            m.put("unitName", it.getUnit());
            m.put("quantity", it.getQty());
            m.put("unitPrice", it.getUnitPrice());
            m.put("itemTotalAmountWithoutTax", it.getAmount());
            m.put("taxPercentage", ratePct);
            m.put("taxAmount", it.getVatAmount());
            m.put("itemTotalAmountWithTax", it.getTotal());
            items.add(m);

            long[] g = taxGroups.computeIfAbsent(ratePct, k -> new long[2]);
            g[0] += it.getAmount();
            g[1] += it.getVatAmount();
        }
        req.put("itemInfo", items);

        List<Map<String, Object>> taxes = new ArrayList<>();
        for (Map.Entry<Integer, long[]> e : taxGroups.entrySet()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("taxPercentage", e.getKey());
            m.put("taxableAmount", e.getValue()[0]);
            m.put("taxAmount", e.getValue()[1]);
            taxes.add(m);
        }
        req.put("taxBreakdowns", taxes);

        Map<String, Object> sum = new LinkedHashMap<>();
        sum.put("sumOfTotalLineAmountWithoutTax", d.getAmountBeforeTax());
        sum.put("totalAmountWithoutTax", d.getAmountBeforeTax());
        sum.put("totalTaxAmount", d.getVatTotal());
        sum.put("totalAmountWithTax", d.getGrandTotal());
        sum.put("totalAmountWithTaxInWords", d.getAmountInWords());
        sum.put("discountAmount", 0);
        req.put("summarizeInfo", sum);

        return req;
    }

    /** "0%"→0 ; "8%"→8 ; "KCT"→-2 (không chịu thuế, theo ViettelInvoiceDto). */
    private static int parseRate(String text) {
        if (text == null) return 0;
        String t = text.trim().toUpperCase();
        if (t.startsWith("KCT")) return -2;
        try { return Integer.parseInt(t.replace("%", "").trim()); }
        catch (Exception e) { return 0; }
    }

    private static String nv(String s) { return s == null ? "" : s; }
    private static String trimRight(String s) {
        if (s == null) return "";
        return s.endsWith("/") ? s.substring(0, s.length() - 1) : s;
    }
}