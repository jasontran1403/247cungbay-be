// src/main/java/vn/cungbay247/vmb/mail/service/MailThreadKey.java
package vn.cungbay247.vmb.mail.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Khóa gộp chuỗi hội thoại.
 *
 * Hai thư về chung một mối khi thỏa MỘT trong hai điều, và luôn phải CÙNG
 * tiêu đề (đã bỏ tiền tố RE:/FW:):
 *
 *   1. Thư này trả lời thư kia — References / In-Reply-To có Message-ID của
 *      nhau. Điều kiện cùng tiêu đề là chốt chặn: nhiều người soạn thư mới
 *      bằng cách bấm Reply vào thư cũ rồi sửa tiêu đề, không chặn thì chuỗi
 *      References nối dài mãi và cả năm thư dồn vào một mối.
 *   2. Hai thư nằm LIỀN NHAU theo thời gian — dành cho thư trùng tiêu đề mà
 *      không có quan hệ trả lời (hệ thống gửi tự động hai lần chẳng hạn).
 *
 * Vì phụ thuộc các thư khác nên khóa không tính được từ một thư đơn lẻ —
 * {@code MailService.regroupThreads()} duyệt cả hộp thư rồi gán lại.
 */
public final class MailThreadKey {

    private static final Pattern PREFIX =
            Pattern.compile("^\\s*(re|fw|fwd|tr|trl)\\s*(\\[\\d+\\])?\\s*:\\s*", Pattern.CASE_INSENSITIVE);

    private MailThreadKey() { }

    /** Khóa tạm lúc lưu thư mới, trước khi vòng gán lại chạy. */
    public static String provisional(String messageId) {
        return cut("m:" + (messageId == null ? "" : messageId), 500);
    }

    /** Khóa của một chuỗi, lấy theo id thư cũ nhất nên ổn định giữa các lần gán. */
    public static String run(Long firstId) {
        return "r:" + firstId;
    }

    private static final Pattern REF = Pattern.compile("<[^<>\\s]+>");

    /** Tách danh sách Message-ID trong header References / In-Reply-To. */
    public static List<String> parseRefs(String raw) {
        List<String> out = new ArrayList<>();
        if (raw == null || raw.isBlank()) return out;
        Matcher m = REF.matcher(raw);
        while (m.find()) {
            String id = m.group();
            if (!out.contains(id)) out.add(id);
        }
        return out;
    }

    /** Gộp danh sách Message-ID thành một chuỗi để lưu DB. */
    public static String joinRefs(List<String> refs) {
        if (refs == null || refs.isEmpty()) return null;
        return cut(String.join(" ", refs), 4000);
    }

    /** Bỏ mọi tiền tố RE:/FW: lồng nhau, hạ chữ thường, gộp khoảng trắng. */
    public static String normalize(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        for (int i = 0; i < 10; i++) {
            String t = PREFIX.matcher(s).replaceFirst("");
            if (t.equals(s)) break;
            s = t;
        }
        return s.toLowerCase(Locale.ROOT).replaceAll("\\s+", " ").trim();
    }

    private static String cut(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }
}
