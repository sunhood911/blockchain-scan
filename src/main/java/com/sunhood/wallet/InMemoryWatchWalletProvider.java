package com.sunhood.wallet;

import com.sunhood.config.TronScanProperties;
import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * {@link WatchWalletProvider} 的內存實現：持有需要核銷的錢包地址集合，
 * 啟動時從配置 {@code tron.watch-wallets} 初始化，運行時可通過 API 動態增刪。
 * 地址僅做 trim 存儲，由各鏈掃描任務按各自格式過濾與歸一（Tron/BSC/Solana 地址格式不同）。
 * In-memory implementation of {@link WatchWalletProvider}: holds the watched wallet address set,
 * initialized from {@code tron.watch-wallets} at startup, and mutable at runtime via the API.
 * Addresses are stored trimmed only; each chain's scan task filters/normalizes by its own format.
 */
@Component
public class InMemoryWatchWalletProvider implements WatchWalletProvider {

    private final Set<String> wallets = ConcurrentHashMap.newKeySet();
    private final TronScanProperties properties;

    public InMemoryWatchWalletProvider(TronScanProperties properties) {
        this.properties = properties;
    }

    @PostConstruct
    public void init() {
        // 啟動時從配置初始化。Initialize from config at startup.
        addWallets(properties.getWatchWallets());
    }

    @Override
    public Set<String> getWatchWallets() {
        return Set.copyOf(wallets);
    }

    /** 新增一個錢包地址（僅 trim；各鏈任務自行歸一）。Add one wallet address (trim only; each chain normalizes on its own). */
    public void addWallet(String address) {
        String trimmed = address == null ? null : address.trim();
        if (trimmed != null && !trimmed.isEmpty()) {
            wallets.add(trimmed);
        }
    }

    /** 批量新增錢包地址。Add multiple wallet addresses. */
    public void addWallets(Collection<String> addresses) {
        if (addresses == null) {
            return;
        }
        for (String address : addresses) {
            addWallet(address);
        }
    }

    /** 用給定的地址集合整體替換。Replace the whole set with the given addresses. */
    public void setWallets(Collection<String> addresses) {
        wallets.clear();
        addWallets(addresses);
    }

    /** 移除一個錢包地址。Remove one wallet address. */
    public boolean removeWallet(String address) {
        String trimmed = address == null ? null : address.trim();
        return trimmed != null && !trimmed.isEmpty() && wallets.remove(trimmed);
    }
}
