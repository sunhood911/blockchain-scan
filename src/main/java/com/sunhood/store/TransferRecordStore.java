package com.sunhood.store;

import com.sunhood.model.Chain;
import com.sunhood.model.TransferEvent;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 收款流水（USDT 入賬）記錄的內存存儲，供查詢接口使用。
 * In-memory store for collection flow (USDT incoming-transfer) records, used by the query API.
 */
@Component
public class TransferRecordStore {

    private final List<TransferEvent> records = new CopyOnWriteArrayList<>();

    /**
     * 記錄一筆收款流水。
     * Record one incoming-transfer flow.
     */
    public void add(TransferEvent event) {
        if (event != null) {
            records.add(event);
        }
    }

    /**
     * 查詢全部收款流水。
     * Query all collection flow records.
     */
    public List<TransferEvent> listAll() {
        return new ArrayList<>(records);
    }

    /**
     * 按「鏈 → 收款錢包集合」批量過濾（空則返回全部）。
     * Filter by "chain -> recipient wallets" (empty map returns all).
     */
    public List<TransferEvent> listByChainWallets(Map<Chain, List<String>> chainWallets) {
        if (chainWallets == null || chainWallets.isEmpty()) {
            return listAll();
        }
        return records.stream()
                .filter(e -> {
                    List<String> wallets = chainWallets.get(e.getChain());
                    return wallets != null && wallets.contains(e.getTo());
                })
                .toList();
    }
}
