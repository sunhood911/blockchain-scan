package com.sunhood.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 波場掃描配置（前綴 tron.*，對應 application.properties 的 tron 前綴）。
 * Tron scan configuration (prefix tron.*, matching the tron prefix in application.properties).
 */
@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "tron")
public class TronScanProperties {

    /** TronGrid API 基礎地址（主網 mainnet https://api.trongrid.io，測試網 testnet https://nile.trongrid.io） */
    private String gridUrl = "https://api.trongrid.io";

    /**
     * TronGrid API Key（請求頭 TRON-PRO-API-KEY）。
     * TronGrid API key (TRON-PRO-API-KEY request header).
     */
    private String apiKey;

    /**
     * USDT(TRC20) 合約地址。
     * USDT(TRC20) contract address.
     */
    private String usdtContract = "TR7NHqjeKQxGTCi8q8ZY4pL8otSzgjLj6t";

    /** 要監聽的錢包地址集合：這些地址收到 USDT 入賬時觸發 TransferListener。
     *  Wallet addresses to watch: a TransferListener is triggered when one of them receives USDT. */
    private List<String> watchWallets = new ArrayList<>();

    /**
     * 首次運行 / 進度落後過舊時的回溯窗口（分鐘）。
     * Back-scan window in minutes (first run / progress too stale).
     */
    private long backScanMinutes = 30;
}
