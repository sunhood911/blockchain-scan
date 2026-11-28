package com.sunhood.wallet;

import com.sunhood.model.Chain;

import java.util.Set;

/**
 * 掃描時獲取「需要核銷（監聽收款）」的錢包地址集合（按鏈區分）。
 * Provides the wallet addresses to be watched for incoming transfers, grouped by chain.
 * <p>
 * 各鏈掃描任務每輪調用 {@link #getWatchWallets(Chain)} 取得本鏈需要核銷的錢包地址；
 * 接入方可提供自己的實現（如從數據庫/訂單系統動態查詢）。
 * Each chain's scan task calls {@link #getWatchWallets(Chain)} every round to get its wallets;
 * implementers may supply their own logic (e.g. querying a database or order system).
 */
public interface WatchWalletProvider {

    /**
     * 返回指定鏈需要核銷（監聽收款）的錢包地址集合。
     * Returns the wallet addresses for the given chain.
     */
    Set<String> getWatchWallets(Chain chain);
}
