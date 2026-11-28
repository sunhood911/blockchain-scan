# 區塊鏈掃描 · Blockchain Scan · Multi-chain USDT Scanner

**A minimal multi-chain USDT payment scanner for TRON (TRC20), BSC (BEP-20) and Solana (SPL).**

[![Java](https://img.shields.io/badge/Java-21-blue.svg)](https://openjdk.org/projects/jdk/21/)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-4.0.2-brightgreen.svg)](https://spring.io/projects/spring-boot)
[![Chains](https://img.shields.io/badge/chains-TRON%20%7C%20BSC%20%7C%20Solana-orange.svg)](#)

> 繁體中文 · [English](#english) · [Español](#español) · [Русский](#русский)

**Keywords:** blockchain scanner · USDT scanner · TRC20 · BEP20 · SPL · TRON · BSC · Solana · crypto payment monitoring · USDT deposit detection · on-chain payment listener · crypto reconciliation · Spring Boot · Java 21.

---

## 繁體中文

一個極簡的**多鏈 USDT 收款掃描器**，支援 **TRON (TRC20)**、**BSC (BEP-20)** 與 **Solana (SPL)**，基於 **Spring Boot 4 / Java 21**。

它會定時輪詢三條鏈，偵測「監聽錢包」的 USDT 入賬，寫入內存流水並回調 `TransferListener`。預設實現只打印流水資訊，接入方只需新增自己的實現即可接入真實業務（通知、訂單核銷、落庫、Webhook 等）。

### 特性

- ✅ **多鏈**：TRON TRC20 + BSC BEP20 + Solana SPL 三鏈統一
- ✅ **批量 JSON-RPC**（Solana）與 `eth_getLogs` topics 過濾（BSC），單次請求覆蓋多錢包
- ✅ **指數退避 + 429 限流分類 + 搬幣錢包熔斷**，避免擊穿公共 RPC 額度
- ✅ `only_confirmed` / `finalized` 事件，規避鏈上回滾導致的重複入賬
- ✅ **按鏈區分**的錢包註冊表 + 內存流水存儲
- ✅ 兩個 REST API：批量新增多鏈錢包、批量查詢多鏈流水
- ✅ **可插拔 `TransferListener`**，預設實現只打印流水

### 快速開始

```bash
# 1. 準備：JDK 21+、Maven 3.6+
# 2. 編輯 src/main/resources/application.properties（見下方設定）
# 3. 運行
mvn spring-boot:run
# 或
mvn clean package
java -jar target/blockchain-scan-0.0.1-SNAPSHOT.jar
```

### 接口

```bash
# 批量新增多鏈錢包
curl -X POST http://localhost:8080/api/wallets \
  -H "Content-Type: application/json" \
  -d '{"chains":{"TRON":["T..."],"BSC":["0x..."],"SOLANA":["..."]}}'

# 批量查詢多鏈錢包到賬流水（傳 {} 查全部）
curl -X POST http://localhost:8080/api/transfers/query \
  -H "Content-Type: application/json" \
  -d '{"chains":{"TRON":["T..."],"BSC":["0x..."]}}'
```

### 自訂業務

```java
@Component
public class MyTransferListener implements TransferListener {
    @Override
    public void onTransfer(TransferEvent event) {
        // 你的業務邏輯：檢驗金額、處理訂單等
        System.out.println(event.getChain() + " " + event.getTo() + " +" + event.getAmount() + " USDT");
    }
}
```

### 免責

本項目為學習 / 演示用途，掃描進度與流水僅存於內存，重啟後按回溯視窗重掃（tx_hash 去重）。生產使用建議自行擴展持久化、冪等、多節點分片等，並遵守當地法律法規。

---

## English

A minimal **multi-chain USDT payment scanner** for **TRON (TRC20)**, **BSC (BEP-20)** and **Solana (SPL)**, built on **Spring Boot 4 / Java 21**.

It polls all three chains, detects USDT deposits into the wallets you watch, stores them in memory, and dispatches each hit to a `TransferListener`. The default listener only prints the flow info — add your own implementation for real business logic (notifications, order matching, persistence, webhooks, ...).

### Features

- ✅ **Multi-chain**: TRON TRC20 + BSC BEP20 + Solana SPL in one project
- ✅ **Batched JSON-RPC** (Solana) and `eth_getLogs` topic filtering (BSC) — one request covers many wallets
- ✅ **Exponential backoff + 429 rate-limit classification + high-frequency wallet fuse**
- ✅ `only_confirmed` / `finalized` events to avoid reorg-induced double credits
- ✅ **Chain-aware** wallet registry + in-memory transfer store
- ✅ Two REST APIs: batch-add wallets, batch-query flows across chains
- ✅ **Pluggable `TransferListener`** — the default implementation only prints the flow

### Quick start

```bash
# 1. Requirements: JDK 21+, Maven 3.6+
# 2. Edit src/main/resources/application.properties (see Configuration below)
# 3. Run
mvn spring-boot:run
# or
mvn clean package
java -jar target/blockchain-scan-0.0.1-SNAPSHOT.jar
```

### API

```bash
# Batch-add wallets across chains
curl -X POST http://localhost:8080/api/wallets \
  -H "Content-Type: application/json" \
  -d '{"chains":{"TRON":["T..."],"BSC":["0x..."],"SOLANA":["..."]}}'

# Batch-query incoming flows (send {} to query everything)
curl -X POST http://localhost:8080/api/transfers/query \
  -H "Content-Type: application/json" \
  -d '{"chains":{"TRON":["T..."],"BSC":["0x..."]}}'
```

### Customize

```java
@Component
public class MyTransferListener implements TransferListener {
    @Override
    public void onTransfer(TransferEvent event) {
        // your business logic: validate amount, process orders, ...
        System.out.println(event.getChain() + " " + event.getTo() + " +" + event.getAmount() + " USDT");
    }
}
```

### Disclaimer

For learning / demo purposes. Scan progress and flows are kept in memory only; after a restart the back-scan window is re-scanned (tx_hash dedup). For production, add persistence, idempotency and sharding, and follow your local laws.

---

## Español

Un **escáner de pagos USDT multicadena** minimalista para **TRON (TRC20)**, **BSC (BEP-20)** y **Solana (SPL)**, construido con **Spring Boot 4 / Java 21**.

Consulta las tres cadenas, detecta los depósitos USDT en las carteras vigiladas, los guarda en memoria y envía cada evento a un `TransferListener`. El listener por defecto solo imprime la información del flujo; añade tu propia implementación para la lógica de negocio real (notificaciones, conciliación de pedidos, persistencia, webhooks, ...).

### Características

- ✅ **Multicadena**: TRON TRC20 + BSC BEP20 + Solana SPL
- ✅ **JSON-RPC por lotes** (Solana) y filtrado `eth_getLogs` (BSC) — una petición cubre muchas carteras
- ✅ **Retroceso exponencial + clasificación de 429 + fusible de carteras de alta frecuencia**
- ✅ Eventos `only_confirmed` / `finalized` para evitar abonos duplicados por reorganizaciones
- ✅ Registro de carteras **por cadena** + almacén de flujos en memoria
- ✅ Dos API REST: alta por lotes de carteras, consulta por lotes de flujos
- ✅ **`TransferListener` enchufable** — la implementación por defecto solo imprime el flujo

### Inicio rápido

```bash
# 1. Requisitos: JDK 21+, Maven 3.6+
# 2. Edita src/main/resources/application.properties (ver Configuración)
# 3. Ejecuta
mvn spring-boot:run
# o
mvn clean package
java -jar target/blockchain-scan-0.0.1-SNAPSHOT.jar
```

### API

```bash
# Alta por lotes de carteras multicadena
curl -X POST http://localhost:8080/api/wallets \
  -H "Content-Type: application/json" \
  -d '{"chains":{"TRON":["T..."],"BSC":["0x..."],"SOLANA":["..."]}}'

# Consulta por lotes de flujos (envía {} para consultar todo)
curl -X POST http://localhost:8080/api/transfers/query \
  -H "Content-Type: application/json" \
  -d '{"chains":{"TRON":["T..."],"BSC":["0x..."]}}'
```

### Personalización

```java
@Component
public class MyTransferListener implements TransferListener {
    @Override
    public void onTransfer(TransferEvent event) {
        // tu lógica de negocio: validar importe, procesar pedidos, ...
        System.out.println(event.getChain() + " " + event.getTo() + " +" + event.getAmount() + " USDT");
    }
}
```

### Aviso

Solo para aprendizaje / demostración. El progreso y los flujos se guardan en memoria; al reiniciar se vuelve a escanear la ventana de retroceso (deduplicación por tx_hash). Para producción añade persistencia, idempotencia y fragmentación, y respeta las leyes locales.

---

## Русский

Минималистичный **мультичейн-сканер USDT-платежей** для **TRON (TRC20)**, **BSC (BEP-20)** и **Solana (SPL)** на **Spring Boot 4 / Java 21**.

Сканер опрашивает три сети, обнаруживает входящие USDT на отслеживаемые кошельки, сохраняет их в памяти и передаёт каждое событие в `TransferListener`. Реализация по умолчанию только печатает информацию о платеже — добавьте свою реализацию для реальной бизнес-логики (уведомления, сверка заказов, сохранение в БД, вебхуки и т. д.).

### Возможности

- ✅ **Мультичейн**: TRON TRC20 + BSC BEP20 + Solana SPL
- ✅ **Пакетные JSON-RPC** (Solana) и фильтрация `eth_getLogs` (BSC) — один запрос охватывает много кошельков
- ✅ **Экспоненциальный backoff + классификация 429 + предохранитель для высокочастотных кошельков**
- ✅ События `only_confirmed` / `finalized` — защита от дублей при реорганизациях
- ✅ **Реестр кошельков по сетям** + хранилище платежей в памяти
- ✅ Два REST API: пакетное добавление кошельков и пакетный запрос платежей
- ✅ **Подключаемый `TransferListener`** — по умолчанию только печатает платёж

### Быстрый старт

```bash
# 1. Требования: JDK 21+, Maven 3.6+
# 2. Отредактируйте src/main/resources/application.properties (см. «Конфигурация»)
# 3. Запуск
mvn spring-boot:run
# или
mvn clean package
java -jar target/blockchain-scan-0.0.1-SNAPSHOT.jar
```

### API

```bash
# Пакетное добавление кошельков в разных сетях
curl -X POST http://localhost:8080/api/wallets \
  -H "Content-Type: application/json" \
  -d '{"chains":{"TRON":["T..."],"BSC":["0x..."],"SOLANA":["..."]}}'

# Пакетный запрос входящих платежей (передайте {} для всех)
curl -X POST http://localhost:8080/api/transfers/query \
  -H "Content-Type: application/json" \
  -d '{"chains":{"TRON":["T..."],"BSC":["0x..."]}}'
```

### Своя бизнес-логика

```java
@Component
public class MyTransferListener implements TransferListener {
    @Override
    public void onTransfer(TransferEvent event) {
        // ваша бизнес-логика: проверка суммы, обработка заказов и т. д.
        System.out.println(event.getChain() + " " + event.getTo() + " +" + event.getAmount() + " USDT");
    }
}
```

### Отказ от ответственности

Только для обучения / демонстрации. Прогресс и платежи хранятся в памяти; после перезапуска окно обратного сканирования обрабатывается заново (дедупликация по tx_hash). Для продакшена добавьте персистентность, идемпотентность и шардирование, соблюдайте местные законы.

---

## Configuration / 設定 / Configuración / Конфигурация

```properties
# ===================== TRON (TRC20) =====================
tron.grid-url=https://api.trongrid.io          # testnet: https://nile.trongrid.io
tron.api-key=your-trongrid-api-key             # https://www.trongrid.io/dashboard
tron.usdt-contract=TR7NHqjeKQxGTCi8q8ZY4pL8otSzgjLj6t
tron.watch-wallets[0]=TYourWalletAddress...
tron.back-scan-minutes=30

# ===================== BSC (BEP-20) =====================
bsc.rpc-url=https://bsc-dataseed.binance.org   # use a dedicated node in production
bsc.usdt-contract=0x55d398326f99059fF775485246999027B3197955
bsc.scan.confirm.lag=25
bsc.scan.max.blocks.per.round=2000
bsc.scan.lookback.blocks=8000

# ===================== Solana (SPL) =====================
solana.rpc-url=https://api.mainnet-beta.solana.com   # use Helius / a dedicated node in production
solana.usdt-mint=Es9vMFrzaCERmJfrF4H2FYD4KCoNkY11McCe8BenwNYB
solana.token-program-id=TokenkegQfeZyiNwAJbNbGKPFXCWuBvf9Ss623VQ5DA
solana.ata-program-id=ATokenGPvbdGVxr1b2hvZbsiqW5xWH25efTNsLJA8knL
solana.scan.back.scan.minutes=20
```

> 同時也可以透過 `POST /api/wallets` 動態新增各鏈錢包；`tron.watch-wallets` 只是 TRON 的初始種子。
> You can also add wallets dynamically via `POST /api/wallets`; `tron.watch-wallets` is just the initial TRON seed.

---

## Project Structure / 專案結構

```
src/main/java/com/sunhood/
├── TronScanApplication.java          # @SpringBootApplication + @EnableScheduling
├── config/
│   ├── TronScanProperties.java       # tron.*
│   ├── BscScanProperties.java        # bsc.*
│   └── SolanaScanProperties.java     # solana.*
├── model/
│   ├── Chain.java                    # TRON / BSC / SOLANA
│   └── TransferEvent.java            # chain, from, to, amount, txHash, timestamp
├── service/
│   ├── TronGridService.java          # TronGrid events (time-window + fingerprint paging)
│   ├── BscService.java               # EVM eth_getLogs (topics filter) + backoff
│   └── SolanaService.java            # JSON-RPC batch + ATA derivation + ed25519
├── task/
│   ├── TronScanTask.java             # every 3s
│   ├── BscScanTask.java              # every 3s (block cursor)
│   └── SolanaScanTask.java           # every 30s (signature cursor + batch + fuse)
├── listener/
│   ├── TransferListener.java         # extension point
│   └── LoggingTransferListener.java  # default: only prints the flow
├── wallet/
│   ├── WatchWalletProvider.java      # getWatchWallets(Chain)
│   └── InMemoryWatchWalletProvider.java
├── store/
│   └── TransferRecordStore.java      # in-memory flows + chain filtering
├── controller/
│   ├── WalletController.java         # POST /api/wallets, POST /api/transfers/query
│   └── ChainWalletsRequest.java
└── util/
    └── TronAddressUtil.java          # hex <-> base58
```

---

## SEO Keywords

`blockchain scanner`, `blockchain watcher`, `USDT scanner`, `USDT payment detection`, `TRC20`, `TRC20 USDT`, `BEP20`, `BEP-20 USDT`, `SPL token`, `Solana USDT`, `TRON TRC20`, `BSC BEP20`, `crypto payment monitoring`, `on-chain payments`, `deposit detection`, `crypto reconciliation`, `wallet transaction listener`, `payment gateway`, `web3 payments`, `Spring Boot`, `Java 21`, `scheduled scanner`, `RPC polling`.

---

## Repository Description

> A minimal multi-chain **USDT payment scanner** for **TRON (TRC20)**, **BSC (BEP-20)** and **Solana (SPL)**. It watches wallets, detects incoming USDT transfers, stores them in memory and dispatches each event to a pluggable `TransferListener`. Built with Spring Boot 4 and Java 21. Includes batch add/query REST APIs, exponential backoff, 429 rate-limit handling and a high-frequency wallet fuse.

## Topics

```
blockchain
blockchain-scanner
blockchain-watcher
usdt
usdt-scanner
trc20
tron
bep20
bsc
solana
solana-spl
spl-token
crypto-payments
crypto-payment-monitoring
onchain-payments
deposit-detection
crypto-reconciliation
wallet-scanner
spring-boot
java21
web3
payment-gateway
```
