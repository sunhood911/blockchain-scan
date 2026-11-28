package com.sunhood.model;

import lombok.Value;

import java.math.BigDecimal;

/**
 * 一條鏈上 USDT 入賬事件（已解析、金額已換算為 USDT 數量）。
 * A parsed on-chain USDT incoming-transfer event (amount converted to USDT units).
 */
@Value
public class TransferEvent {

    /**
     * 鏈類型。
     * Chain type.
     */
    Chain chain;

    /**
     * 付款方地址（已按鏈格式歸一）。
     * Sender address (normalized per chain).
     */
    String from;

    /**
     * 收款方地址（已按鏈格式歸一）。
     * Recipient address (normalized per chain).
     */
    String to;

    /**
     * 轉賬金額（USDT）。
     * Transfer amount (USDT).
     */
    BigDecimal amount;

    /**
     * 交易哈希 / 簽名。
     * Transaction hash / signature.
     */
    String txHash;

    /**
     * 鏈上時間戳（毫秒）。
     * On-chain timestamp (ms).
     */
    Long timestamp;
}
