package vn.cungbay247.vmb.service;

import com.itextpdf.html2pdf.ConverterProperties;
import com.itextpdf.html2pdf.HtmlConverter;
import com.itextpdf.layout.font.FontProvider;
import vn.cungbay247.tools.ToolsException;
import vn.cungbay247.vmb.dto.QuoteDtos.QuoteBooking;
import vn.cungbay247.vmb.dto.QuoteDtos.QuoteRequest;
import lombok.extern.log4j.Log4j2;
import org.springframework.stereotype.Service;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Sinh file PDF "Báo giá vé máy bay".
 *
 * ── Thiết kế ───────────────────────────────────────────────────────────────
 * Dùng chung cơ chế với {@code InvoicePdf} ở project originaltaste: nạp template
 * HTML ở classpath, thay placeholder, rồi {@code HtmlConverter.convertToPdf}
 * (iText pdfHTML). Ảnh (logo + mặt vé) nhúng thẳng dạng data-URI base64 nên
 * không phụ thuộc base-URI/đường dẫn file.
 *
 * Mỗi chuyến = 1 trang (page-break-after). Header letterhead + footer thanh toán
 * dùng {@code position: fixed} nên iText tự lặp trên mọi trang.
 *
 * Không đụng DB — chỉ nhận dữ liệu, trả bytes + tên file.
 */
@Service
@Log4j2
public class QuoteService {

    private static final String TEMPLATE_PATH = "vmb/quote-template.html";
    private static final String LOGO_PATH     = "vmb/quote-logo.png";

    /** Font nhúng (Be Vietnam Pro, OFL) — đăng ký vào FontProvider khi render. */
    private static final String[] FONT_PATHS = {
            "vmb/fonts/BeVietnamPro-Regular.ttf",
            "vmb/fonts/BeVietnamPro-Bold.ttf",
    };

    /** FontProvider dựng một lần, tái dùng cho mọi lần render. */
    private final FontProvider fontProvider = buildFontProvider();

    /** Mã sân bay trong ngoặc, vd "(SGN)". */
    private static final Pattern PAREN_CODE = Pattern.compile("\\(\\s*([A-Za-z]{3})\\s*\\)");
    /** Token 3 chữ cái đứng riêng (fallback khi route gõ "SGN - DAD"). */
    private static final Pattern BARE_CODE  = Pattern.compile("\\b([A-Za-z]{3})\\b");

    /** Kết quả sinh PDF. */
    public record QuoteResult(byte[] bytes, String filename) {}

    public QuoteResult generate(QuoteRequest req, List<byte[]> images) {
        if (req == null) throw new ToolsException("Thiếu dữ liệu báo giá.");
        String recipient = safe(req.getRecipientName());
        if (recipient.isEmpty()) throw new ToolsException("Thiếu tên người đặt.");
        List<QuoteBooking> bookings = req.getBookings();
        if (bookings == null || bookings.isEmpty())
            throw new ToolsException("Báo giá cần ít nhất một chuyến.");

        String company = safe(req.getCompanyName());

        // "Kính gửi": khách lẻ → chỉ tên; có công ty → "Tên - CÔNG TY".
        String kinhGui = company.isEmpty() ? recipient : recipient + " - " + company;

        String html = loadTemplate()
                .replace("{{logo}}", logoDataUri())
                .replace("{{pages}}", buildPages(kinhGui, bookings, images));

        byte[] pdf = toPdf(html);
        String filename = buildFilename(req, bookings);
        return new QuoteResult(pdf, filename);
    }

    // ── HTML dựng từng trang ────────────────────────────────────────────────

    private String buildPages(String kinhGui, List<QuoteBooking> bookings, List<byte[]> images) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < bookings.size(); i++) {
            QuoteBooking b = bookings.get(i);
            boolean last = (i == bookings.size() - 1);

            sb.append("<div class=\"page").append(last ? " last" : "").append("\">");
            sb.append("<div class=\"title\">BÁO GIÁ</div>");

            // Bảng thông tin: label nghiêng, value đậm & thẳng hàng.
            sb.append("<table class=\"info\">");
            appendRow(sb, "Kính gửi", kinhGui);
            appendRow(sb, "Hãng vận chuyển", b.getCarrier());
            appendRow(sb, "Hành trình", b.getRoute());
            appendRow(sb, "Ngày hành trình", b.getTravelDate());
            appendRow(sb, "Giá vé", b.getPrice());
            appendRow(sb, "Hành lý", b.getBaggage());

            String cond = safe(b.getConditions());
            if (!cond.isEmpty()) {
                // Nhãn "Điều kiện vé:" nằm trong bảng để thẳng hàng với các label khác.
                sb.append("<tr><td class=\"lbl\">Điều kiện vé:</td><td class=\"val\"></td></tr>");
            }
            sb.append("</table>");

            // Các dòng điều kiện (không canh theo cột value).
            if (!cond.isEmpty()) {
                for (String raw : cond.split("\\r?\\n")) {
                    String item = raw.trim().replaceFirst("^[+\\-*•·]+\\s*", "").trim();
                    if (item.isEmpty()) continue;
                    sb.append("<div class=\"cond-item\">+ ").append(esc(item)).append("</div>");
                }
            }

            byte[] img = imageFor(b, images);
            if (img != null) {
                sb.append("<div class=\"ticket-face\"><img src=\"")
                  .append(imageDataUri(img)).append("\" alt=\"Mặt vé\"/></div>");
            }

            sb.append("</div>");
        }
        return sb.toString();
    }

    private void appendRow(StringBuilder sb, String label, String value) {
        String v = safe(value);
        if (v.isEmpty()) return;
        sb.append("<tr><td class=\"lbl\">").append(esc(label)).append(":</td>")
          .append("<td class=\"val\">").append(esc(v)).append("</td></tr>");
    }

    private byte[] imageFor(QuoteBooking b, List<byte[]> images) {
        Integer idx = b.getImageIndex();
        if (idx == null || images == null || idx < 0 || idx >= images.size()) return null;
        return images.get(idx);
    }

    // ── Tên file ────────────────────────────────────────────────────────────
    //  Báo_giá_<mã hành trình>_<tên cty rút gọn / tên khách>_<dd/MM/yy>.pdf

    private String buildFilename(QuoteRequest req, List<QuoteBooking> bookings) {
        String routeCode = buildRouteCode(bookings);
        String nameSeg   = buildNameSegment(req);
        String date      = LocalDate.now().format(DateTimeFormatter.ofPattern("dd/MM/yy"));
        String raw = "Báo_giá_" + routeCode + "_" + nameSeg + "_" + date + ".pdf";
        return sanitizeFilename(raw);
    }

    /**
     * Ghép mã hành trình từ các chuyến.
     *   - Chuyến nối tiếp (mã cuối chuyến trước == mã đầu chuyến sau) → nối "-"
     *     và bỏ mã trùng: SGN-DAD + DAD-SGN = SGN-DAD-SGN.
     *   - Chuyến rời (không nối) → ngăn bằng "//": SGN-DAD + HUI-SGN = SGN-DAD//HUI-SGN.
     */
    private String buildRouteCode(List<QuoteBooking> bookings) {
        List<List<String>> perBooking = new ArrayList<>();
        for (QuoteBooking b : bookings) {
            List<String> codes = extractCodes(b.getRoute());
            if (!codes.isEmpty()) perBooking.add(codes);
        }
        if (perBooking.isEmpty()) return "HANHTRINH";

        StringBuilder sb = new StringBuilder(String.join("-", perBooking.get(0)));
        String prevLast = perBooking.get(0).get(perBooking.get(0).size() - 1);
        for (int i = 1; i < perBooking.size(); i++) {
            List<String> codes = perBooking.get(i);
            if (codes.get(0).equals(prevLast)) {
                for (int j = 1; j < codes.size(); j++) sb.append("-").append(codes.get(j));
            } else {
                sb.append("//").append(String.join("-", codes));
            }
            prevLast = codes.get(codes.size() - 1);
        }
        return sb.toString();
    }

    private List<String> extractCodes(String route) {
        List<String> codes = new ArrayList<>();
        if (route == null) return codes;
        Matcher m = PAREN_CODE.matcher(route);
        while (m.find()) codes.add(m.group(1).toUpperCase());
        if (codes.isEmpty()) {
            Matcher b = BARE_CODE.matcher(route);
            while (b.find()) codes.add(b.group(1).toUpperCase());
        }
        return codes;
    }

    /** Lấy tên công ty rút gọn (ưu tiên override), fallback 3 từ cuối của tên công ty, rồi tên khách. */
    private String buildNameSegment(QuoteRequest req) {
        String override = safe(req.getFileShortName());
        if (!override.isEmpty()) return override;

        String company = safe(req.getCompanyName());
        if (!company.isEmpty()) return lastWords(company, 3);

        return safe(req.getRecipientName());
    }

    private String lastWords(String s, int n) {
        String[] parts = s.trim().split("\\s+");
        if (parts.length <= n) return s.trim();
        StringBuilder sb = new StringBuilder();
        for (int i = parts.length - n; i < parts.length; i++) {
            if (sb.length() > 0) sb.append(' ');
            sb.append(parts[i]);
        }
        return sb.toString();
    }

    /** Bỏ ký tự không hợp lệ cho tên file (giữ "/" cho mã hành trình rời). */
    private String sanitizeFilename(String name) {
        // Loại control chars + các ký tự Windows cấm, trừ "/" (dùng cho "//")
        String cleaned = name.replaceAll("[\\\\:*?\"<>|\\x00-\\x1F]", "")
                             .replaceAll("\\s+", " ")
                             .trim();
        return cleaned.isEmpty() ? "Bao_gia.pdf" : cleaned;
    }

    // ── iText & tài nguyên ──────────────────────────────────────────────────

    private byte[] toPdf(String html) {
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            ConverterProperties props = new ConverterProperties();
            if (fontProvider != null) props.setFontProvider(fontProvider);
            HtmlConverter.convertToPdf(
                    new ByteArrayInputStream(html.getBytes(StandardCharsets.UTF_8)), out, props);
            return out.toByteArray();
        } catch (Exception e) {
            log.error("[VMB] render báo giá PDF", e);
            throw new ToolsException("Không tạo được file báo giá.",
                    "convertToPdf lỗi: " + e.getMessage(), e);
        }
    }

    /**
     * Dựng FontProvider nhúng font Be Vietnam Pro (OFL) từ classpath.
     * Không bật font hệ thống → PDF render giống nhau ở mọi môi trường.
     * Nếu lỗi đọc font, trả về {@code null} để fallback font mặc định của iText.
     */
    private FontProvider buildFontProvider() {
        try {
            FontProvider fp = new FontProvider();
            int loaded = 0;
            for (String path : FONT_PATHS) {
                try (InputStream in = QuoteService.class.getClassLoader().getResourceAsStream(path)) {
                    if (in == null) { log.warn("[VMB] thiếu font {}", path); continue; }
                    fp.addFont(in.readAllBytes());
                    loaded++;
                }
            }
            if (loaded == 0) {
                log.warn("[VMB] không nạp được font nào — dùng font mặc định iText");
                return null;
            }
            return fp;
        } catch (Exception e) {
            log.warn("[VMB] không dựng được FontProvider: {}", e.getMessage());
            return null;
        }
    }

    private String loadTemplate() {
        try (InputStream in = QuoteService.class.getClassLoader().getResourceAsStream(TEMPLATE_PATH)) {
            if (in == null) throw new ToolsException("Không tìm thấy template báo giá.");
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (ToolsException e) {
            throw e;
        } catch (Exception e) {
            throw new ToolsException("Không đọc được template báo giá.", e.getMessage(), e);
        }
    }

    private String logoDataUri() {
        try (InputStream in = QuoteService.class.getClassLoader().getResourceAsStream(LOGO_PATH)) {
            if (in == null) return "";
            String b64 = Base64.getEncoder().encodeToString(in.readAllBytes());
            return "data:image/png;base64," + b64;
        } catch (Exception e) {
            log.warn("[VMB] không nạp được logo báo giá: {}", e.getMessage());
            return "";
        }
    }

    private String imageDataUri(byte[] img) {
        // Nhận diện nhanh JPEG vs PNG; mặc định PNG.
        String mime = "image/png";
        if (img.length > 2 && (img[0] & 0xFF) == 0xFF && (img[1] & 0xFF) == 0xD8) mime = "image/jpeg";
        return "data:" + mime + ";base64," + Base64.getEncoder().encodeToString(img);
    }

    private static String safe(String s) { return s == null ? "" : s.trim(); }

    private static String esc(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&#39;");
    }
}
