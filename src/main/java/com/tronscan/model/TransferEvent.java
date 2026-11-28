package com.tronscan.model;

import lombok.Value;

import java.math.BigDecimal;

/**
 * 一條 USDT(TRC20) Transfer 事件（已解析、金額已按 6 位小數換算為 USDT 數量）。
 * A parsed USDT(TRC20) Transfer event (the amount is already converted to USDT units by dividing by 10^6).
 */
@Value
public class TransferEvent {

    /** 付款方地址（已歸一為 base58 T... 格式）。Sender address (normalized to base58 T... format). */
    String from;

    /** 收款方地址（已歸一為 base58 T... 格式）。Recipient address (normalized to base58 T... format). */
    String to;

    /** 轉賬金額（USDT，已除以 10^6）。Transfer amount (USDT, already divided by 10^6). */
    BigDecimal amount;

    /** 交易哈希。Transaction hash. */
    String txHash;

    /** 鏈上時間戳（毫秒）。On-chain timestamp in milliseconds. */
    Long timestamp;
}
