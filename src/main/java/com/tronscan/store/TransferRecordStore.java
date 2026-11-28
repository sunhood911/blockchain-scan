package com.tronscan.store;

import com.tronscan.model.TransferEvent;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 收款流水（USDT 入賬）記錄的內存存儲，供查詢接口使用。
 * In-memory store for collection flow (USDT incoming-transfer) records, used by the query API.
 */
@Component
public class TransferRecordStore {

    private final List<TransferEvent> records = new CopyOnWriteArrayList<>();

    /** 記錄一筆收款流水。Record one incoming-transfer flow. */
    public void add(TransferEvent event) {
        if (event != null) {
            records.add(event);
        }
    }

    /** 查詢全部收款流水。Query all collection flow records. */
    public List<TransferEvent> listAll() {
        return new ArrayList<>(records);
    }

    /** 按收款錢包地址查詢收款流水。Query collection flow records by recipient wallet address. */
    public List<TransferEvent> listByWallet(String wallet) {
        return records.stream()
                .filter(e -> wallet.equals(e.getTo()))
                .toList();
    }
}
