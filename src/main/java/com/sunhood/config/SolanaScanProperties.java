package com.sunhood.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Solana 掃描配置（前綴 solana.*，對應 application.properties 的 solana 節點）。
 * Solana scan configuration (prefix solana.*, matching the solana section in application.properties).
 */
@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "solana")
public class SolanaScanProperties {

    /**
     * Solana RPC 節點。
     * Solana RPC endpoint.
     */
    private String rpcUrl;

    /**
     * USDT SPL Mint 地址。
     * USDT SPL mint address.
     */
    private String usdtMint;

    /**
     * SPL Token 程序 ID。
     * SPL token program id.
     */
    private String tokenProgramId = "TokenkegQfeZyiNwAJbNbGKPFXCWuBvf9Ss623VQ5DA";

    /**
     * ATA 程序 ID。
     * ATA program id.
     */
    private String ataProgramId = "ATokenGPvbdGVxr1b2hvZbsiqW5xWH25efTNsLJA8knL";

    /**
     * 掃描子配置。
     * Scan sub-config.
     */
    private final Scan scan = new Scan();

    @Getter
    @Setter
    public static class Scan {
        /**
         * 首次發現錢包（無游標）時回溯掃描的時長（分鐘）。
         * Back-scan minutes on first wallet discovery (no cursor).
         */
        private long backScanMinutes = 20;
        /**
         * 搬幣熔斷子配置。
         * Fuse sub-config.
         */
        private final Fuse fuse = new Fuse();
    }

    @Getter
    @Setter
    public static class Fuse {
        /**
         * 熔斷開關。
         * Fuse enabled.
         */
        private boolean enabled = true;
        /**
         * 連續拉滿輪數閾值。
         * Consecutive full-round threshold.
         */
        private int rounds = 3;
        /**
         * 熔斷冷卻時長（分鐘）。
         * Cooldown minutes.
         */
        private long cooldownMinutes = 30;
    }
}
