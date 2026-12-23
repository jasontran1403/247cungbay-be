package vn.cungbay247.vmb.service;

import vn.cungbay247.vmb.entity.ExchangeRate;
import vn.cungbay247.vmb.repository.ExchangeRateRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;

/**
 * ── 2026-11-19 ──────────────────────────────────────────────
 * Quản lý tỷ giá quy đổi theo ngày. Mặc định có sẵn danh sách tiền tệ; mỗi
 * ngày user cập nhật 1 lần. Tỷ giá lưu dạng số nguyên VND cho 1 đơn vị.
 */
@Service
@RequiredArgsConstructor
@Log4j2
public class ExchangeRateService {

    /**
     * Danh sách tiền tệ mặc định. Từ 2026-11-22 rút gọn chỉ còn USD —
     * các currency khác bỏ không dùng. Dữ liệu cũ (nếu có) vẫn giữ trong DB
     * nhưng sẽ không prefill vào `currencies()`.
     *
     * Muốn thêm currency sau này: append vào list này; muốn xóa dữ liệu cũ
     * trong DB chạy: DELETE FROM vmb_exchange_rate WHERE currency <> 'USD';
     */
    public static final List<String> DEFAULT_CURRENCIES = List.of("USD");

    private static final ZoneId ZONE = ZoneId.of("Asia/Ho_Chi_Minh");

    private final ExchangeRateRepository repo;

    public String today() {
        return LocalDate.now(ZONE).toString();   // yyyy-MM-dd
    }

    /**
     * Danh sách tiền tệ UI hiển thị. 2026-11-22 chỉ trả về {@link #DEFAULT_CURRENCIES}
     * (= ["USD"]). KHÔNG còn append các currency cũ trong DB (CNY/JPY/EUR/…)
     * để UI gọn gàng, dù data cũ vẫn được giữ trong bảng.
     */
    @Transactional(readOnly = true)
    public List<String> currencies() {
        return new ArrayList<>(DEFAULT_CURRENCIES);
    }

    /**
     * Upsert tỷ giá cho 1 ngày. {@code rates} = map currency→rate (số VND).
     * Giá trị rỗng/null bị bỏ qua (không ghi đè). Trả về tỷ giá ngày đó sau khi lưu.
     */
    @Transactional
    public List<ExchangeRate> upsertDay(String rateDate, Map<String, String> rates, String username) {
        String date = (rateDate == null || rateDate.isBlank()) ? today() : rateDate.trim();
        long now = System.currentTimeMillis();
        if (rates != null) {
            for (Map.Entry<String, String> e : rates.entrySet()) {
                String cur = e.getKey() == null ? "" : e.getKey().trim().toUpperCase();
                if (cur.isEmpty()) continue;
                String val = normalizeInt(e.getValue());
                if (val == null) continue;   // rỗng → không cập nhật ô này
                ExchangeRate r = repo.findByRateDateAndCurrency(date, cur).orElse(null);
                if (r == null) {
                    r = ExchangeRate.builder()
                            .rateDate(date).currency(cur).rate(val)
                            .createdAt(now).updatedAt(now).createdBy(username).build();
                } else {
                    r.setRate(val);
                    r.setUpdatedAt(now);
                }
                repo.save(r);
            }
        }
        return repo.findByRateDateOrderByCurrencyAsc(date);
    }

    /** Tỷ giá 1 ngày → map currency→rate. */
    @Transactional(readOnly = true)
    public Map<String, String> ratesOn(String rateDate) {
        Map<String, String> m = new LinkedHashMap<>();
        for (ExchangeRate r : repo.findByRateDateOrderByCurrencyAsc(rateDate)) {
            m.put(r.getCurrency(), r.getRate());
        }
        return m;
    }

    /**
     * Tỷ giá "hiện hành": với mỗi tiền tệ, lấy bản ghi mới nhất (ngày gần nhất).
     * Dùng cho panel tỷ giá hiện tại + prefill booking + lệnh /tygia.
     */
    @Transactional(readOnly = true)
    public Map<String, String> latestPerCurrency() {
        Map<String, String> m = new LinkedHashMap<>();
        for (String cur : currencies()) {
            repo.findTopByCurrencyOrderByRateDateDesc(cur)
                    .ifPresent(r -> m.put(cur, r.getRate()));
        }
        return m;
    }

    /** Tỷ giá mới nhất của 1 tiền tệ (null nếu chưa có). */
    @Transactional(readOnly = true)
    public String latestRate(String currency) {
        if (currency == null) return null;
        return repo.findTopByCurrencyOrderByRateDateDesc(currency.trim().toUpperCase())
                .map(ExchangeRate::getRate).orElse(null);
    }

    /**
     * Lịch sử: gom theo ngày (mới nhất trước), mỗi ngày là map currency→rate.
     * Trả về list [{ date, rates:{...} }] để FE dựng bảng (mỗi tiền tệ 1 cột).
     */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> history() {
        LinkedHashMap<String, Map<String, String>> byDate = new LinkedHashMap<>();
        // 2026-11-22: chỉ trả các currency đang được dùng (= DEFAULT_CURRENCIES).
        // Data cũ của CNY/JPY/EUR/… vẫn còn trong DB nhưng không lên UI.
        var activeCurrencies = new java.util.HashSet<>(DEFAULT_CURRENCIES);
        for (ExchangeRate r : repo.findAllByOrderByRateDateDescCurrencyAsc()) {
            if (!activeCurrencies.contains(r.getCurrency())) continue;
            byDate.computeIfAbsent(r.getRateDate(), k -> new LinkedHashMap<>())
                    .put(r.getCurrency(), r.getRate());
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map.Entry<String, Map<String, String>> e : byDate.entrySet()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("date", e.getKey());
            row.put("rates", e.getValue());
            out.add(row);
        }
        return out;
    }

    // ── helpers ─────────────────────────────────────────

    /** Chuẩn hóa về số nguyên (bỏ mọi ký tự không phải số). null nếu rỗng. */
    private static String normalizeInt(String s) {
        if (s == null) return null;
        String digits = s.replaceAll("[^0-9]", "");
        return digits.isEmpty() ? null : digits;
    }
}