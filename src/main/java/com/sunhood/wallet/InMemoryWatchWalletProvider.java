package com.sunhood.wallet;

import com.sunhood.config.TronScanProperties;
import com.sunhood.model.Chain;
import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * {@link WatchWalletProvider} 的內存實現：按鏈持有需要核銷的錢包地址集合，
 * 啟動時從配置 {@code tron.watch-wallets} 初始化 TRON 錢包，運行時可通過 API 動態增刪（各鏈獨立）。
 * In-memory implementation of {@link WatchWalletProvider}: holds watched wallet addresses per chain,
 * initialized from {@code tron.watch-wallets} at startup, and mutable at runtime via the API (per chain).
 */
@Component
public class InMemoryWatchWalletProvider implements WatchWalletProvider {

    private final Map<Chain, Set<String>> walletsByChain = new ConcurrentHashMap<>();
    private final TronScanProperties properties;

    public InMemoryWatchWalletProvider(TronScanProperties properties) {
        this.properties = properties;
    }

    @PostConstruct
    public void init() {
        // 啟動時從配置初始化 TRON 錢包。
        // Initialize TRON wallets from config at startup.
        addWallets(Chain.TRON, properties.getWatchWallets());
    }

    @Override
    public Set<String> getWatchWallets(Chain chain) {
        return Set.copyOf(walletsByChain.computeIfAbsent(chain, k -> ConcurrentHashMap.newKeySet()));
    }

    /**
     * 新增一個指定鏈的錢包地址（僅 trim；各鏈任務自行歸一）。
     * Add one wallet address for a chain (trim only).
     */
    public void addWallet(Chain chain, String address) {
        String trimmed = address == null ? null : address.trim();
        if (trimmed != null && !trimmed.isEmpty()) {
            walletsByChain.computeIfAbsent(chain, k -> ConcurrentHashMap.newKeySet()).add(trimmed);
        }
    }

    /**
     * 批量新增指定鏈的錢包地址。
     * Add multiple wallet addresses for a chain.
     */
    public void addWallets(Chain chain, Collection<String> addresses) {
        if (addresses == null) {
            return;
        }
        for (String address : addresses) {
            addWallet(chain, address);
        }
    }

    /**
     * 用給定的地址集合整體替換指定鏈。
     * Replace the whole set for a chain.
     */
    public void setWallets(Chain chain, Collection<String> addresses) {
        walletsByChain.computeIfAbsent(chain, k -> ConcurrentHashMap.newKeySet()).clear();
        addWallets(chain, addresses);
    }

    /**
     * 移除指定鏈的一個錢包地址。
     * Remove one wallet address for a chain.
     */
    public boolean removeWallet(Chain chain, String address) {
        String trimmed = address == null ? null : address.trim();
        Set<String> set = walletsByChain.get(chain);
        return trimmed != null && !trimmed.isEmpty() && set != null && set.remove(trimmed);
    }
}
