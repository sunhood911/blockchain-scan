package com.tronscan.wallet;

import java.util.Set;

/**
 * 波場掃描時獲取「需要核銷（監聽收款）」的錢包地址集合。
 * Provides the wallet addresses that need to be verified (watched for incoming transfers) during the Tron scan.
 * <p>
 * 掃描任務每輪都會調用 {@link #getWatchWallets()} 取得需要核銷的錢包地址；
 * 接入方可提供自己的實現（如從數據庫/訂單系統動態查詢）。
 * The scan task calls {@link #getWatchWallets()} every round to get the wallets to verify;
 * implementers may supply their own logic (e.g. querying a database or order system dynamically).
 */
public interface WatchWalletProvider {

    /**
     * 返回需要核銷（監聽收款）的錢包地址集合（base58 格式）。
     * Returns the wallet addresses (base58 format) to be watched for incoming transfers.
     */
    Set<String> getWatchWallets();
}
