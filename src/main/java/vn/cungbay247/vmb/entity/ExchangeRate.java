package vn.cungbay247.vmb.entity;

import jakarta.persistence.*;
import lombok.*;

/**
 * ── 2026-11-19 ──────────────────────────────────────────────
 * Tỷ giá quy đổi theo NGÀY và theo TIỀN TỆ. Mỗi ngày user cập nhật 1 lần vào
 * đầu ca; mỗi (ngày, tiền tệ) là 1 bản ghi.
 *
 *   rateDate  — "yyyy-MM-dd" (ngày áp dụng tỷ giá)
 *   currency  — mã tiền tệ: USD | CNY | JPY | THB | EUR | SGD | AUD | CHF | HKD | KRW | RUB | …
 *   rate      — số VND cho 1 đơn vị tiền tệ (String, số nguyên, cùng convention money VMB)
 *
 * Bảng: vmb_exchange_rate · unique (rate_date, currency).
 */
@Entity
@Table(name = "vmb_exchange_rate", uniqueConstraints = {
        @UniqueConstraint(name = "uq_vmb_fx_date_cur", columnNames = {"rate_date", "currency"})
}, indexes = {
        @Index(name = "idx_vmb_fx_date", columnList = "rate_date"),
        @Index(name = "idx_vmb_fx_cur",  columnList = "currency")
})
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
public class ExchangeRate {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** Ngày áp dụng — "yyyy-MM-dd". */
    @Column(name = "rate_date", nullable = false, length = 10)
    private String rateDate;

    /** Mã tiền tệ (HOA). */
    @Column(name = "currency", nullable = false, length = 10)
    private String currency;

    /** Tỷ giá — số VND cho 1 đơn vị (String, số nguyên). */
    @Column(name = "rate", length = 30)
    private String rate;

    @Column(name = "created_at", nullable = false)
    private Long createdAt;

    @Column(name = "updated_at", nullable = false)
    private Long updatedAt;

    @Column(name = "created_by", length = 100)
    private String createdBy;
}
