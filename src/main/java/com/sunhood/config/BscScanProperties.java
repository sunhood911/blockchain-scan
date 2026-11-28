package com.sunhood.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * BSC 掃描配置（前綴 bsc.*，對應 application.properties 的 bsc 節點）。
 * BSC scan configuration (prefix bsc.*, matching the bsc section in application.properties).
 */
@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "bsc")
public class BscScanProperties {

    /**
     * BSC RPC 節點。
     * BSC RPC endpoint.
     */
    private String rpcUrl;

    /**
     * USDT-BEP20 合約地址。
     * USDT-BEP20 contract address.
     */
    private String usdtContract;

    /**
     * 掃描子配置。
     * Scan sub-config.
     */
    private final Scan scan = new Scan();

    @Getter
    @Setter
    public static class Scan {
        /**
         * 確認滯後區塊數（防重組）。
         * Confirm lag blocks (anti-reorg).
         */
        private long confirmLag = 25;
        /**
         * 單輪最大推進區塊數。
         * Max blocks advanced per round.
         */
        private long maxBlocksPerRound = 2000;
        /**
         * 回溯搜索上限（區塊數）。
         * Lookback cap (blocks).
         */
        private long lookbackBlocks = 8000;
    }
}
