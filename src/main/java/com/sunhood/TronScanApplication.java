package com.sunhood;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 波場 USDT 入賬掃描器（開源演示）。
 * Tron USDT incoming-transfer scanner (open-source demo).
 * <p>
 * 啟動後作為純後台掃描任務運行：輪詢 TronGrid 的 USDT(TRC20) Transfer 事件，
 * 監聽 {@code tron.watch-wallets} 配置的錢包地址，收到入賬時回調 {@code TransferListener}。
 * <p>
 * Runs as a pure background task after startup: it polls TronGrid for USDT(TRC20) Transfer events,
 * watches the wallet addresses configured in {@code tron.watch-wallets}, and calls {@code TransferListener}
 * whenever an incoming transfer arrives.
 */
@SpringBootApplication
@EnableScheduling
public class TronScanApplication {

    public static void main(String[] args) {
        SpringApplication.run(TronScanApplication.class, args);
    }
}
