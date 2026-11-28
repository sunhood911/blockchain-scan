# Blockchain Scan

一个极简的**波场（TRON）USDT 入账扫描器**，基于 Spring Boot。

它会定时轮询 [TronGrid](https://www.trongrid.io) 的 **USDT(TRC20) `Transfer` 事件**，当 `tron.watch-wallets` 中配置的钱包地址收到入账时，回调一个 **`TransferListener`** 接口。项目默认提供 `LoggingTransferListener`，**方法内只打印流水信息**，接入方只需新增一个自己的实现即可接入真实业务。

> 本项目从内部支付系统的波场扫链代码中抽离、精简而来，去掉数据库与业务耦合，仅保留“扫链 → 账号变动回调”的最小闭环，适合作为学习、二次开发或开源宣传的起点。

## 特性

- ✅ 全链时间窗扫描，`min_block_timestamp + fingerprint` 自动翻页，单轮可覆盖大量区块
- ✅ 只扫描 `only_confirmed=true` 的已固化事件，规避链上回滚导致的重复入账
- ✅ 进度（链上时间戳）内存维护 + 空闲降频 + 落后自动截断，停机/积压后快速追平
- ✅ hex 地址（`0x41...`/`41...`）自动归一为 base58（`T...`）地址
- ✅ 通过 `TransferListener` 接口解耦，可注册多个监听器，默认实现只打印流水
- ✅ 无数据库依赖，开箱即跑

## 工作原理

```
每 3 秒一轮
   │
   ▼
计算安全边界 safeTs = now - 80s（容忍事件固化/索引延迟）
   │
   ▼
按时间窗 [进度, safeTs] 请求 TronGrid 的 USDT Transfer 事件（升序，自动翻页）
   │
   ▼
过滤收款方 ∈ tron.watch-wallets 的入账（tx_hash 去重）
   │
   ▼
逐条回调 TransferListener.onTransfer(event)  ← 默认实现只打印流水
   │
   ▼
推进扫描进度；追平后降频到 10s/轮
```

## 快速开始

### 1. 准备

- JDK 21+
- Maven 3.6+

### 2. 配置

编辑 `src/main/resources/application.properties`：

```properties
tron.grid-url=https://api.trongrid.io          # 测试网改为 https://nile.trongrid.io
tron.api-key=your-trongrid-api-key             # https://www.trongrid.io/dashboard 申请
tron.usdt-contract=TR7NHqjeKQxGTCi8q8ZY4pL8otSzgjLj6t   # USDT(TRC20) 主网合约
tron.watch-wallets[0]=TYourWatchAddress111111111111111111111   # 要监听的钱包地址
tron.back-scan-minutes=30
```

### 3. 运行

```bash
mvn spring-boot:run
```

或打包后运行：

```bash
mvn clean package
java -jar target/blockchain-scan-0.0.1-SNAPSHOT.jar
```

当监听地址收到 USDT 入账时，控制台会打印：

```
[USDT入账流水] from=T... to=T... amount=100.000000 USDT txHash=... chainTime=2026-11-28 17:00:00
```

## 自定义处理（新增你的 TransferListener）

默认实现只打印流水。要接入真实业务（通知、落库、HTTP 回调等），新增一个 Bean：

```java
@Component
public class MyTransferListener implements TransferListener {
    @Override
    public void onTransfer(TransferEvent event) {
        // 你的业务逻辑
        System.out.println("收到入账: " + event.getFrom() + " -> " + event.getTo()
                + ", " + event.getAmount() + " USDT, tx=" + event.getTxHash());
    }
}
```

只要它被 Spring 扫描到，就会和默认实现一起被回调（`TronScanTask` 注入的是 `List<TransferListener>`，支持多个监听器并存）。

## 配置项

| 配置 | 默认值 | 说明 |
| --- | --- | --- |
| `tron.grid-url` | `https://api.trongrid.io` | TronGrid 地址，测试网为 `https://nile.trongrid.io` |
| `tron.api-key` | 空 | TronGrid API Key（`TRON-PRO-API-KEY`） |
| `tron.usdt-contract` | `TR7NHqjeKQxGTCi8q8ZY4pL8otSzgjLj6t` | USDT(TRC20) 合约地址 |
| `tron.watch-wallets` | 空 | 监听的钱包地址列表（base58 或 hex） |
| `tron.back-scan-minutes` | `30` | 首次运行 / 进度落后过旧时的回溯窗口（分钟） |

## 项目结构

```
src/main/java/com/tronscan/
├── TronScanApplication.java      # 启动类（@EnableScheduling）
├── config/
│   └── TronScanProperties.java   # tron.* 配置绑定
├── model/
│   └── TransferEvent.java        # 转账事件模型
├── service/
│   └── TronGridService.java      # TronGrid 客户端（事件拉取 + 解析）
├── task/
│   └── TronScanTask.java         # 定时扫描任务
├── listener/
│   ├── TransferListener.java     # 账号变动监听接口（扩展点）
│   └── LoggingTransferListener.java  # 默认实现：只打印流水
└── util/
    └── TronAddressUtil.java      # hex ↔ base58 地址转换
```

## 说明与免责

- 本项目为**学习 / 演示用途**，扫描进度仅保存在内存中，进程重启后按回溯窗口重新扫描（已处理 tx_hash 在内存中去重，重启后可能对窗口内入账重复打印）。
- 生产使用建议自行扩展：进度持久化、tx_hash 持久化去重、监听器幂等、多节点分片等。
- 请自行申请 TronGrid API Key 并注意其配额与限流。
- 本项目不构成任何投资建议，请遵守当地法律法规。
