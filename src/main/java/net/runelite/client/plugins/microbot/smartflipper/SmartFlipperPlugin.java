package net.runelite.client.plugins.microbot.smartflipper;

import com.google.inject.Inject;
import com.google.inject.Provides;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDescriptor;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.events.GameTick;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.ui.overlay.OverlayManager;
import com.dkdkinin.smartflipper.market.FlipPlanBuilder;
import com.dkdkinin.smartflipper.market.MarketScanner;
import com.dkdkinin.smartflipper.market.PendingSellBook;
import com.dkdkinin.smartflipper.market.PendingSellPosition;
import com.dkdkinin.smartflipper.market.PendingSellStore;
import com.dkdkinin.smartflipper.market.Opportunity;
import com.dkdkinin.smartflipper.market.WikiPriceClient;
import net.runelite.client.plugins.microbot.Microbot;
import net.runelite.client.plugins.microbot.util.bank.Rs2Bank;
import net.runelite.client.plugins.microbot.util.bank.enums.BankLocation;
import net.runelite.client.plugins.microbot.util.grandexchange.Rs2GrandExchange;
import net.runelite.client.plugins.microbot.util.inventory.Rs2Inventory;
import net.runelite.client.plugins.microbot.util.walker.Rs2Walker;
import net.runelite.client.plugins.microbot.util.walker.WalkerState;
import net.runelite.client.plugins.microbot.api.npc.models.Rs2NpcModel;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.Optional;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

@PluginDescriptor(
        name = "Smart Flipper",
        description = "Automatically finds and manages guarded Grand Exchange trades.",
        tags = {"grand exchange", "flipping", "market", "prices"},
        authors = {"dkdkinin-eng"},
        version = "0.3.0",
        minClientVersion = "2.6.74",
        isExternal = true
)
public class SmartFlipperPlugin extends Plugin {
    private static final org.slf4j.Logger log =
            org.slf4j.LoggerFactory.getLogger(SmartFlipperPlugin.class);

    // Internal policy values are constants, not Config methods. RuneLite's
    // Config proxy only supports registered @ConfigItem methods.
    private static final int MAX_QUOTE_AGE_SECONDS = 180;
    private static final int MINIMUM_VOLUME_5M = 10;
    private static final double MINIMUM_RETURN_PERCENT = 0.1;
    private static final int SCAN_INTERVAL_SECONDS = 15;
    // Starter accounts need to be allowed to trade low-value items; the ROI,
    // liquidity and fresh-quote checks remain the primary quality filters.
    private static final int MINIMUM_NET_PROFIT_PER_ITEM = 1;
    private static final int GE_ARRIVAL_DISTANCE_TILES = 8;
    private static final long POST_LOGIN_SETTLE_MILLIS = 5_000L;
    private static final long POST_GE_OPEN_SETTLE_MILLIS = 2_500L;
    // After two unfilled buy attempts, rotate to other items instead of
    // selecting the same stale candidate on the next 15-second scan.
    private static final long NO_FILL_ITEM_COOLDOWN_MILLIS = TimeUnit.MINUTES.toMillis(15);

    @Inject
    private SmartFlipperConfig config;

    @Inject
    private OverlayManager overlayManager;

    @Inject
    private SmartFlipperOverlay overlay;

    private volatile ExecutorService scannerExecutor;
    private volatile ExecutorService executionExecutor;
    private volatile ExecutorService navigationExecutor;
    private final AtomicBoolean navigationInProgress = new AtomicBoolean(false);
    private volatile String navigationTarget = "";
    private volatile String navigationStatus = "Not started";
    private volatile long navigationWorkerGeneration = -1L;
    @Inject
    private SmartFlipperScript script;
    private final AtomicBoolean marketScanInProgress = new AtomicBoolean(false);
    private volatile boolean marketScanCompleted = true;
    private volatile boolean sessionReady;
    private volatile boolean sessionLossRecoveryRequired;
    private volatile long sessionGeneration;
    private volatile boolean bankrollReadyForWorkflow;
    private volatile boolean geReadyForWorkflow;
    private volatile long lastGeAuditEpochMillis;
    private volatile long lastProcessedScanEpochMillis;
    private volatile long marketScanTaskGeneration = -1L;
    private volatile long workflowErrorAtMillis;
    private final AtomicBoolean executionInProgress = new AtomicBoolean(false);
    private volatile long executionWorkerGeneration = -1L;
    private volatile Future<?> executionFuture;
    private volatile Thread executionWorkerThread;
    private final java.util.concurrent.ConcurrentHashMap<Integer, Long> noFillCooldownUntil =
            new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.concurrent.ConcurrentHashMap<Integer, Long> pendingSellRetryAfterMillis =
            new java.util.concurrent.ConcurrentHashMap<>();
    private volatile WikiPriceClient priceClient;
    private volatile ScanHistoryWriter historyWriter;
    private volatile ExecutionHistoryWriter executionHistoryWriter;
    private volatile GrandExchangeReadOnlyGateway geGateway;
    private volatile GrandExchangeOfferSubmitter offerSubmitter;
    private volatile GrandExchangeOwnedOfferController offerController;
    private volatile FlipExecutionCoordinator executionCoordinator;
    private volatile com.dkdkinin.smartflipper.market.OwnedOfferLedger ownedOfferLedger;
    private volatile com.dkdkinin.smartflipper.market.OfferOwnershipReconciler ownershipReconciler;
    private volatile PendingSellBook pendingSellBook;
    private volatile PendingSellStore pendingSellStore;
    private volatile String geSlotStatus = "Not checked";
    private volatile long currentInventoryGp;
    private volatile List<Opportunity> opportunities = List.of();
    private volatile String scanStatus = "Waiting for first scan";
    private volatile long lastScanEpochMillis;
    private volatile long lastMarketScanEpochMillis;
    private volatile long lastWalkAttemptMillis;
    private volatile long lastBankWalkAttemptMillis;
    private volatile long lastBankOpenAttemptMillis;
    private volatile long lastBankModeAttemptMillis;
    private volatile long bankOpenedAtMillis;
    private volatile long lastPinAttemptMillis;
    private volatile long pendingBankWithdrawalStartGp;
    private volatile long pendingBankWithdrawalTargetGp;
    private volatile long pendingBankWithdrawalStartedAtMillis;
    private volatile long lastOpenAttemptMillis;
    private volatile long loggedInSinceMillis;
    private volatile long geOverviewSinceMillis;
    private volatile boolean reachedGrandExchange;
    private volatile boolean executionPaused;
    private volatile boolean geSnapshotValid;
    // Check the bank once per login. An empty bank must not send the player
    // into an endless bank <-> GE loop; available inventory GP remains usable.
    private volatile boolean bankrollCheckComplete;
    private volatile long foreignOfferCount;
    private volatile long mismatchedOfferCount;
    private volatile long lastAutomaticRecoveryAttemptMillis;
    private volatile Path recoveryFlagPath;
    private volatile Path inProgressFlagPath;
    private volatile Path bankWithdrawalFlagPath;

    @Provides
    SmartFlipperConfig provideConfig(ConfigManager configManager) {
        // Remove the obsolete opt-in key left by older builds. Trading is
        // automatic now; there is no separate enable switch.
        configManager.unsetConfiguration("smartflipper", "liveTradingEnabled");
        return configManager.getConfig(SmartFlipperConfig.class);
    }

    @Override
    protected void startUp() {
        overlayManager.add(overlay);
        priceClient = new WikiPriceClient("SmartFlipper/0.3.0 (github.com/dkdkinin-eng/chat)");
        Path historyDirectory = Paths.get(System.getProperty("user.home"),
                ".microbot", "smartflipper");
        recoveryFlagPath = historyDirectory.resolve("recovery-required.flag");
        inProgressFlagPath = historyDirectory.resolve("execution-in-progress.flag");
        bankWithdrawalFlagPath = historyDirectory.resolve("bank-withdrawal-pending.flag");
        executionPaused = Files.exists(recoveryFlagPath) || Files.exists(inProgressFlagPath)
                || Files.exists(bankWithdrawalFlagPath);
        if (Files.exists(inProgressFlagPath) && !Files.exists(recoveryFlagPath)) {
            pauseExecution("Previous live execution was interrupted. Inspect the GE and inventory before resuming.");
        } else if (Files.exists(bankWithdrawalFlagPath) && !Files.exists(recoveryFlagPath)) {
            pauseExecution("A previous bank withdrawal was interrupted. Check inventory and bank balance before resuming.");
        }
        historyWriter = new ScanHistoryWriter(historyDirectory, 20);
        executionHistoryWriter = new ExecutionHistoryWriter(historyDirectory, 30);
        geGateway = new GrandExchangeReadOnlyGateway();
        ownedOfferLedger = new com.dkdkinin.smartflipper.market.OwnedOfferLedger();
        pendingSellBook = new PendingSellBook();
        pendingSellStore = new PendingSellStore(historyDirectory.resolve("pending-sells.json"));
        try {
            List<PendingSellPosition> restored = pendingSellStore.load();
            pendingSellBook.replaceAll(restored);
            for (PendingSellPosition position : restored) {
                if (position.slot() >= 0) {
                    if (position.remainingQuantity() > Integer.MAX_VALUE
                            || position.currentSellPrice() > Integer.MAX_VALUE
                            || !ownedOfferLedger.register(new com.dkdkinin.smartflipper.market.OwnedOfferLedger.OwnedOffer(
                                    position.slot(), position.itemId(),
                                    com.dkdkinin.smartflipper.market.OwnedOfferLedger.Side.SELL,
                                    Math.toIntExact(position.remainingQuantity()),
                                    Math.toIntExact(position.currentSellPrice()),
                                    position.sellPlacedAtMillis()))) {
                        throw new IOException("Could not restore ownership for pending sell " + position.itemName());
                    }
                }
            }
        } catch (IOException | RuntimeException restoreFailure) {
            pauseExecution("Pending sell recovery data is invalid: " + restoreFailure.getMessage());
            log.error("Smart Flipper could not restore pending sell positions", restoreFailure);
        }
        ownershipReconciler = new com.dkdkinin.smartflipper.market.OfferOwnershipReconciler();
        offerSubmitter = new GrandExchangeOfferSubmitter(geGateway, ownedOfferLedger);
        offerController = new GrandExchangeOwnedOfferController(geGateway, ownedOfferLedger);
        executionCoordinator = new FlipExecutionCoordinator(geGateway, offerSubmitter,
                offerController, priceClient, MAX_QUOTE_AGE_SECONDS,
                MINIMUM_VOLUME_5M, MINIMUM_RETURN_PERCENT, 2.0, () -> sessionReady);
        executionExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread thread = new Thread(r, "SmartFlipper-TradeExecutor");
            thread.setDaemon(true);
            return thread;
        });
        scannerExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread thread = new Thread(r, "SmartFlipper-MarketScanner");
            thread.setDaemon(true);
            return thread;
        });
        navigationExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread thread = new Thread(r, "SmartFlipper-Navigation");
            thread.setDaemon(true);
            return thread;
        });
        script.attach(this);
        script.run(config);
        if (executionPaused) {
            log.warn("Automated trading paused: recovery flag exists at {}", recoveryFlagPath);
        }
        log.info("Smart Flipper started. Progressive automated GE trading is active.");
    }

    void setWorkflowStatus(String status) {
        scanStatus = status == null ? "" : status;
        Microbot.status = scanStatus;
    }

    boolean isSessionReady() { return sessionReady; }
    boolean isBankrollReady() { return bankrollReadyForWorkflow; }
    boolean hasInventoryGpForScan() { return currentInventoryGp > 0; }
    boolean isGeReady() { return geReadyForWorkflow; }
    boolean isExecutionPaused() { return executionPaused; }
    boolean isExecutionInProgress() { return executionInProgress.get(); }
    boolean isMarketScanInProgress() { return marketScanInProgress.get(); }
    boolean isMarketScanComplete() { return marketScanCompleted && !marketScanInProgress.get(); }

    boolean isMarketScanDue() {
        return lastMarketScanEpochMillis <= 0
                || System.currentTimeMillis() - lastMarketScanEpochMillis
                    >= Math.max(15, SCAN_INTERVAL_SECONDS) * 1000L;
    }

    boolean hasUnprocessedMarketData() {
        return lastScanEpochMillis > 0 && lastScanEpochMillis > lastProcessedScanEpochMillis;
    }

    boolean isWorkflowErrorCooldownElapsed() {
        return workflowErrorAtMillis > 0
                && System.currentTimeMillis() - workflowErrorAtMillis >= 5_000L;
    }

    private void updateSessionReadiness(boolean ready) {
        if (sessionReady && !ready) {
            sessionGeneration++;
            if (executionInProgress.get()) {
                Future<?> activeTrade = executionFuture;
                if (activeTrade != null) {
                    boolean cancelled = activeTrade.cancel(true);
                    if (cancelled && executionWorkerThread == null) {
                        executionInProgress.set(false);
                        executionWorkerGeneration = -1L;
                        executionFuture = null;
                    }
                }
                executionPaused = true;
                sessionLossRecoveryRequired = true;
                scanStatus = "Automation paused: game session ended during an active trade";
            }
            stopNavigationExecutor(sessionGeneration - 1L, "Stopped after session change");
        }
        sessionReady = ready;
    }

    private void persistSessionLossRecoveryIfNeeded() {
        if (!sessionLossRecoveryRequired) return;
        sessionLossRecoveryRequired = false;
        pauseExecution("Game session ended during an active trade; inspect the GE and inventory before resuming.");
    }

    @Subscribe
    public void onGameStateChanged(GameStateChanged event) {
        if (event.getGameState() != net.runelite.api.GameState.LOGGED_IN) {
            updateSessionReadiness(false);
        }
    }

    @Subscribe
    public void onGameTick(GameTick event) {
        net.runelite.api.Client client = Microbot.getClient();
        net.runelite.api.Player player = client == null ? null : client.getLocalPlayer();
        boolean ready = client != null
                && client.getGameState() == net.runelite.api.GameState.LOGGED_IN
                && player != null && player.getWorldLocation() != null;
        updateSessionReadiness(ready);
    }

    void onWorkflowWaitingForLogin() {
        if (sessionReady) return;
        loggedInSinceMillis = 0;
        bankrollCheckComplete = false;
        bankrollReadyForWorkflow = false;
        geReadyForWorkflow = false;
        reachedGrandExchange = false;
        geOverviewSinceMillis = 0;
        lastOpenAttemptMillis = 0;
        lastWalkAttemptMillis = 0;
        lastBankWalkAttemptMillis = 0;
        lastBankOpenAttemptMillis = 0;
        lastBankModeAttemptMillis = 0;
        bankOpenedAtMillis = 0;
        lastPinAttemptMillis = 0;
        geSnapshotValid = false;
        lastGeAuditEpochMillis = 0;
        lastMarketScanEpochMillis = 0;
        lastScanEpochMillis = 0;
        lastProcessedScanEpochMillis = 0;
        opportunities = List.of();
        scanStatus = "Waiting for login";
    }

    void prepareBankrollStep() {
        if (!sessionReady || executionInProgress.get()) return;
        boolean ready = ensureWorkingBankroll()
                || (pendingSellBook != null && pendingSellBook.size() > 0);
        bankrollReadyForWorkflow = ready;
    }

    void openGrandExchangeStep() {
        if (!sessionReady || executionInProgress.get()) return;
        geReadyForWorkflow = ensureGrandExchangeOpen();
    }

    void auditGrandExchangeStep() {
        if (!sessionReady || executionInProgress.get()) return;
        long now = System.currentTimeMillis();
        if (now - lastGeAuditEpochMillis < 5_000L) return;
        lastGeAuditEpochMillis = now;
        geReadyForWorkflow = ensureGrandExchangeOpen();
        if (!geReadyForWorkflow) return;
        updateGeSlotStatus();
        maybeSchedulePendingSellMaintenance();
    }

    void startMarketScanStep() {
        if (!sessionReady || marketScanInProgress.get()) return;
        if (scannerExecutor == null || scannerExecutor.isShutdown()) {
            scanStatus = "Market scanner is unavailable";
            marketScanCompleted = true;
            return;
        }
        if (config == null) {
            opportunities = List.of();
            scanStatus = "Scanner paused in settings";
            marketScanCompleted = true;
            return;
        }

        long now = System.currentTimeMillis();
        boolean tradeActiveAtStart = executionInProgress.get();
        long scanBudget = maxGpPerTrade();
        if (!tradeActiveAtStart) {
            if (Microbot.getClientThread() == null) {
                scanStatus = "Waiting for inventory snapshot";
                marketScanCompleted = true;
                return;
            }
            Optional<Integer> inventoryGp = Microbot.getClientThread()
                    .runOnClientThreadOptional(() -> Rs2Inventory.itemQuantity(995));
            if (!inventoryGp.isPresent()) {
                scanStatus = "Waiting for inventory snapshot";
                marketScanCompleted = true;
                return;
            }
            currentInventoryGp = inventoryGp.get();
            scanBudget = Math.min(scanBudget, currentInventoryGp);
            if (currentInventoryGp <= 0) {
                opportunities = List.of();
                scanStatus = pendingSellBook != null && pendingSellBook.size() > 0
                        ? "No free GP; monitoring resting sell offers"
                        : "No GP available after bankroll check";
                marketScanCompleted = true;
                return;
            }
        }

        if (Microbot.getClientThread() == null) {
            scanStatus = "Waiting for world-state snapshot";
            marketScanCompleted = true;
            return;
        }
        Optional<Boolean> membersWorldSnapshot = Microbot.getClientThread()
                .runOnClientThreadOptional(() -> {
                    net.runelite.api.Client client = Microbot.getClient();
                    if (client == null || client.getWorldType() == null) return null;
                    return client.getWorldType().contains(net.runelite.api.WorldType.MEMBERS);
                });
        if (!membersWorldSnapshot.isPresent()) {
            scanStatus = "Waiting for world-state snapshot";
            marketScanCompleted = true;
            return;
        }

        final long budget = scanBudget;
        final boolean membersWorld = membersWorldSnapshot.get();
        final long scanSessionGeneration = sessionGeneration;
        final WikiPriceClient scanPriceClient = priceClient;
        final ScanHistoryWriter scanHistoryWriter = historyWriter;
        if (scanPriceClient == null) {
            marketScanCompleted = true;
            scanStatus = "Market price client is unavailable";
            return;
        }
        // Only start the scan interval after all live client snapshots and
        // scanner dependencies are ready. A temporary missing snapshot must
        // not suppress the first real scan for another 15 seconds.
        lastMarketScanEpochMillis = now;
        marketScanCompleted = false;
        if (!marketScanInProgress.compareAndSet(false, true)) {
            marketScanCompleted = false;
            return;
        }
        marketScanTaskGeneration = scanSessionGeneration;
        try {
            scannerExecutor.submit(() -> {
                try {
                    MarketScanner scanner = new MarketScanner(
                            scanPriceClient,
                            MAX_QUOTE_AGE_SECONDS,
                            MINIMUM_VOLUME_5M,
                            MINIMUM_RETURN_PERCENT,
                            status -> {
                                if (scanSessionGeneration == sessionGeneration && sessionReady
                            && !executionInProgress.get()) scanStatus = status;
                            });
                    List<Opportunity> found = scanner.scan(budget, null, membersWorld);
                    if (scanSessionGeneration != sessionGeneration || !sessionReady) return;
                    opportunities = found;
                    lastScanEpochMillis = System.currentTimeMillis();
                    if (scanHistoryWriter != null) {
                        try {
                            scanHistoryWriter.record(found, lastScanEpochMillis);
                        } catch (IOException historyFailure) {
                            log.warn("Could not save Smart Flipper scan history: {}", historyFailure.getMessage());
                        }
                    }
                    // Keep the scanner's final rejection/eligibility counts visible.
                    // Replacing them here with a generic empty-result message hid
                    // the exact reason starter items were being rejected.
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    opportunities = List.of();
                    scanStatus = "Market scan interrupted";
                } catch (IOException | RuntimeException failure) {
                    opportunities = List.of();
                    if (scanSessionGeneration == sessionGeneration && sessionReady) {
                        scanStatus = "Market data unavailable: " + failure.getMessage();
                    }
                    log.warn("Smart Flipper market scan failed: {}", failure.getMessage());
                } finally {
                    if (marketScanTaskGeneration == scanSessionGeneration) {
                        marketScanCompleted = true;
                        marketScanInProgress.set(false);
                        marketScanTaskGeneration = -1L;
                    }
                }
            });
        } catch (RuntimeException rejected) {
            marketScanCompleted = true;
            marketScanInProgress.set(false);
            marketScanTaskGeneration = -1L;
            scanStatus = "Could not queue market scan: " + rejected.getMessage();
            log.error("Smart Flipper could not queue market scan", rejected);
        }
    }

    void processCandidatesStep() {
        if (!sessionReady || executionInProgress.get()) return;
        Optional<UiSnapshot> ui = readUiSnapshot();
        if (!geReadyForWorkflow || !ui.isPresent() || !ui.get().geOpen
                || ui.get().geOfferScreen || ui.get().geSetupVisible) {
            geReadyForWorkflow = false;
            scanStatus = "Market data ready; waiting for GE overview";
            return;
        }
        maybeExecute(opportunities);
        lastProcessedScanEpochMillis = lastScanEpochMillis;
    }

    void waitForTradeStep() {
        if (executionInProgress.get()) {
            scanStatus = "Trade execution active; market discovery remains available";
        }
    }

    void recoveryStep() {
        if (!sessionReady) {
            scanStatus = "Recovery waiting for login";
            return;
        }
        attemptAutomaticRecovery();
    }

    void workflowErrorIdleStep() {
        scanStatus = "Workflow error; waiting before safe retry";
    }

    void recordWorkflowError(String state, Exception error) {
        workflowErrorAtMillis = System.currentTimeMillis();
        scanStatus = "Workflow error in " + state + ": "
                + (error == null ? "unknown error" : String.valueOf(error.getMessage()));
        log.error("Smart Flipper workflow failed in state {}", state, error);
    }

    /**
     * Ensure a usable GP float before travelling to/opening the GE.
     * Bank access is disabled during an active trade and withdrawals are
     * limited by the selected capital mode's per-trade budget.
     */
    /**
     * Return from GE details or setup and verify the live postcondition.
     * Microbot 2.6.74's isOfferScreenOpen() does not include the setup widget,
     * so the explicit setup visibility check is required for compatibility.
     */
    private boolean restoreGeOverview(UiSnapshot before, String statusPrefix) {
        if (before == null) {
            scanStatus = statusPrefix + "; no pre-action interface snapshot";
            return false;
        }
        if (!before.geOfferScreen && !before.geSetupVisible) {
            return before.geOpen;
        }

        Rs2GrandExchange.backToOverview();
        Optional<UiSnapshot> after = readUiSnapshot();
        if (!after.isPresent()) {
            scanStatus = statusPrefix + "; waiting for a fresh interface snapshot";
            return false;
        }
        UiSnapshot current = after.get();
        if (current.geOpen && !current.geOfferScreen && !current.geSetupVisible) {
            geOverviewSinceMillis = System.currentTimeMillis();
            scanStatus = statusPrefix + "; GE overview confirmed";
            return true;
        }
        scanStatus = current.geOfferScreen || current.geSetupVisible
                ? statusPrefix + "; GE setup/details screen still visible"
                : statusPrefix + "; GE interface closed; waiting to reopen";
        return false;
    }

    private Optional<UiSnapshot> readUiSnapshot() {
        if (Microbot.getClientThread() == null) return Optional.empty();
        return Microbot.getClientThread().runOnClientThreadOptional(() -> {
            net.runelite.api.Client client = Microbot.getClient();
            if (client == null) return null;
            boolean bankOpen = Rs2Bank.isOpen();
            long bankEpoch = bankOpen ? Rs2Bank.getBankLiveEpoch() : 0L;
            int bankGp = bankOpen && bankEpoch > 0 ? Rs2Bank.count(995) : 0;
            boolean withdrawAsItem = bankOpen && Rs2Bank.hasWithdrawAsItem();
            return new UiSnapshot(
                    bankOpen, bankEpoch, bankGp, withdrawAsItem,
                    Rs2GrandExchange.isOpen(),
                    Rs2GrandExchange.isOfferScreenOpen(),
                    net.runelite.client.plugins.microbot.util.widget.Rs2Widget.isWidgetVisible(
                            net.runelite.api.gameval.InterfaceID.GeOffers.SETUP),
                    Rs2Bank.isBankPinWidgetVisible());
        });
    }

    private static final class UiSnapshot {
        private final boolean bankOpen;
        private final long bankLiveEpoch;
        private final int bankGp;
        private final boolean withdrawAsItem;
        private final boolean geOpen;
        private final boolean geOfferScreen;
        private final boolean geSetupVisible;
        private final boolean bankPinVisible;

        private UiSnapshot(boolean bankOpen, long bankLiveEpoch, int bankGp,
                           boolean withdrawAsItem, boolean geOpen, boolean geOfferScreen,
                           boolean geSetupVisible, boolean bankPinVisible) {
            this.bankOpen = bankOpen;
            this.bankLiveEpoch = bankLiveEpoch;
            this.bankGp = bankGp;
            this.withdrawAsItem = withdrawAsItem;
            this.geOpen = geOpen;
            this.geOfferScreen = geOfferScreen;
            this.geSetupVisible = geSetupVisible;
            this.bankPinVisible = bankPinVisible;
        }
    }

    private synchronized void ensureNavigationExecutor() {
        if (navigationExecutor == null || navigationExecutor.isShutdown()) {
            navigationExecutor = Executors.newSingleThreadExecutor(r -> {
                Thread thread = new Thread(r, "SmartFlipper-Navigation");
                thread.setDaemon(true);
                return thread;
            });
        }
    }

    private synchronized void stopNavigationExecutor(long generation, String status) {
        if (navigationExecutor != null) {
            List<Runnable> cancelled = navigationExecutor.shutdownNow();
            navigationExecutor = null;
            if (!cancelled.isEmpty()) {
                navigationInProgress.set(false);
                navigationWorkerGeneration = -1L;
            }
        }
        if (!navigationInProgress.get()) {
            navigationTarget = "";
            navigationStatus = status;
        }
    }

    private void requestNavigation(net.runelite.api.coords.WorldPoint target, int arrivalDistance,
                                   String targetName) {
        if (navigationInProgress.get()) return;
        ensureNavigationExecutor();
        if (!navigationInProgress.compareAndSet(false, true)) return;
        final long workerGeneration = sessionGeneration;
        navigationWorkerGeneration = workerGeneration;
        navigationTarget = targetName;
        navigationStatus = "Walking to " + targetName;
        try {
            navigationExecutor.submit(() -> {
                try {
                    if (Thread.currentThread().isInterrupted() || workerGeneration != sessionGeneration) return;
                    WalkerState result = Rs2Walker.walkWithState(target, arrivalDistance);
                    if (workerGeneration == sessionGeneration
                            && navigationWorkerGeneration == workerGeneration) {
                        navigationStatus = result == WalkerState.ARRIVED
                                ? "Arrived at " + targetName
                                : targetName + " route " + result + ": " + Rs2Walker.getLastUnreachableReason();
                    }
                } catch (RuntimeException failure) {
                    if (workerGeneration == sessionGeneration) {
                        navigationStatus = targetName + " navigation error: " + failure.getMessage();
                    }
                    log.warn("Smart Flipper {} navigation failed", targetName, failure);
                } finally {
                    if (navigationWorkerGeneration == workerGeneration) {
                        navigationInProgress.set(false);
                        navigationWorkerGeneration = -1L;
                        if (workerGeneration != sessionGeneration) {
                            navigationTarget = "";
                            navigationStatus = "Stopped after session change";
                        }
                    }
                }
            });
        } catch (RuntimeException rejected) {
            navigationInProgress.set(false);
            navigationWorkerGeneration = -1L;
            navigationStatus = targetName + " navigation could not be queued";
            log.warn("Smart Flipper could not queue {} navigation", targetName, rejected);
        }
    }

    private Optional<Integer> distanceToBank() {
        if (Microbot.getClientThread() == null) return Optional.empty();
        return Microbot.getClientThread().runOnClientThreadOptional(() -> {
            net.runelite.api.Client client = Microbot.getClient();
            net.runelite.api.Player player = client == null ? null : client.getLocalPlayer();
            if (player == null || player.getWorldLocation() == null) return null;
            return player.getWorldLocation().distanceTo(BankLocation.GRAND_EXCHANGE.getWorldPoint());
        });
    }

    private boolean ensureWorkingBankroll() {
        if (!sessionReady) {
            loggedInSinceMillis = 0;
            bankrollCheckComplete = false;
            scanStatus = "Waiting for login";
            return false;
        }
        long now = System.currentTimeMillis();
        if (loggedInSinceMillis == 0) {
            loggedInSinceMillis = now;
            scanStatus = "Login detected; allowing client to settle";
            return false;
        }
        if (now - loggedInSinceMillis < POST_LOGIN_SETTLE_MILLIS) {
            scanStatus = "Waiting after login";
            return false;
        }
        if (Microbot.getClientThread() == null) {
            scanStatus = "Waiting for client";
            return false;
        }
        Optional<Integer> inventory = Microbot.getClientThread()
                .runOnClientThreadOptional(() -> Rs2Inventory.itemQuantity(995));
        if (!inventory.isPresent()) {
            scanStatus = "Waiting for inventory snapshot";
            return false;
        }
        currentInventoryGp = inventory.get();
        // A withdrawal request is treated as pending until its exact inventory
        // balance is observed. Never issue the same withdrawal again just because
        // the bank/inventory container update was delayed.
        if (pendingBankWithdrawalTargetGp > 0) {
            if (currentInventoryGp >= pendingBankWithdrawalTargetGp) {
                if (!Rs2Bank.closeBank()) {
                    scanStatus = "GP withdrawal confirmed; waiting for bank to close";
                    return false;
                }
                try {
                    if (bankWithdrawalFlagPath == null) {
                        pauseExecution("Bank withdrawal completed but its recovery marker path is unavailable.");
                        return false;
                    }
                    Files.deleteIfExists(bankWithdrawalFlagPath);
                } catch (IOException markerFailure) {
                    pauseExecution("GP withdrawal completed but its marker could not be cleared: "
                            + markerFailure.getMessage());
                    return false;
                }
                bankOpenedAtMillis = 0;
                pendingBankWithdrawalStartGp = 0;
                pendingBankWithdrawalTargetGp = 0;
                pendingBankWithdrawalStartedAtMillis = 0;
                bankrollCheckComplete = true;
                reachedGrandExchange = false;
                geOverviewSinceMillis = 0;
                scanStatus = "Bankroll ready: " + currentInventoryGp + " GP";
                return true;
            }
            if (now - pendingBankWithdrawalStartedAtMillis >= 15_000L) {
                pauseExecution("Bank withdrawal outcome is uncertain. Inspect inventory and bank balance before resuming; no duplicate withdrawal will be sent.");
                return false;
            }
            scanStatus = "Waiting for GP withdrawal confirmation: "
                    + currentInventoryGp + "/" + pendingBankWithdrawalTargetGp + " GP";
            return false;
        }

        // Bank access is a once-per-login check, not a condition tied to the
        // current inventory balance. Resetting this at 0 GP caused an empty
        // bank to be reopened every five seconds forever.
        if (bankrollCheckComplete) {
            scanStatus = currentInventoryGp > 0
                    ? "Using available inventory GP: " + currentInventoryGp
                    : "No inventory GP; bank check already completed";
            return currentInventoryGp > 0;
        }
        if (navigationInProgress.get()) {
            scanStatus = "Waiting for active navigation to " + navigationTarget;
            return false;
        }
        long targetFloat = maxGpPerTrade();
        if (currentInventoryGp >= targetFloat) {
            bankrollCheckComplete = true;
            return true;
        }

        Optional<UiSnapshot> uiSnapshot = readUiSnapshot();
        if (!uiSnapshot.isPresent()) {
            scanStatus = "Waiting for bank/GE interface snapshot";
            return false;
        }
        UiSnapshot ui = uiSnapshot.get();

        // Leave any GE detail/setup page before travelling to the bank.
        if (ui.geOfferScreen || ui.geSetupVisible) {
            restoreGeOverview(ui, "Returning to GE overview before bank access");
            return false;
        }
        if (ui.geOpen) {
            Rs2GrandExchange.closeExchange();
            scanStatus = "Closing GE before bank access";
            return false;
        }

        if (!ui.bankOpen) {
            Optional<Integer> bankDistance = distanceToBank();
            if (!bankDistance.isPresent()) {
                scanStatus = "Waiting for bank navigation position";
                return false;
            }
            if (bankDistance.get() > 4) {
                if (navigationInProgress.get() && "BANK".equals(navigationTarget)) {
                    scanStatus = "Walking to Grand Exchange bank";
                    return false;
                }
                WalkerState walkStep = Rs2Walker.walkStep(
                        BankLocation.GRAND_EXCHANGE.getWorldPoint(), 4);
                if (walkStep == WalkerState.ARRIVED) {
                    scanStatus = "Bank route reached; confirming position";
                    return false;
                } else if (walkStep == WalkerState.MOVING) {
                    scanStatus = "Walking to Grand Exchange bank";
                    return false;
                } else if (walkStep == WalkerState.EXIT) {
                    scanStatus = "Microbot walker is not ready for bank navigation";
                    if (currentInventoryGp > 0) {
                        bankrollCheckComplete = true;
                        return true;
                    }
                    return false;
                } else {
                    if (now - lastBankWalkAttemptMillis < 30_000L) {
                        scanStatus = navigationStatus.contains("UNREACHABLE")
                                ? "Bank route unavailable; waiting before retry"
                                : "Waiting for full bank route";
                        if (currentInventoryGp > 0 && (navigationStatus.contains("UNREACHABLE") || navigationStatus.contains("EXIT"))) {
                            bankrollCheckComplete = true;
                            return true;
                        }
                        return false;
                    }
                    lastBankWalkAttemptMillis = now;
                    requestNavigation(BankLocation.GRAND_EXCHANGE.getWorldPoint(), 4, "BANK");
                    scanStatus = "Using full Microbot route to Grand Exchange bank";
                    return false;
                }
            }
        }

        if (!ui.bankOpen) {
            bankOpenedAtMillis = 0;
            if (now - lastBankOpenAttemptMillis < 3_000L) {
                scanStatus = "Waiting for bank interface confirmation";
                return false;
            }
            lastBankOpenAttemptMillis = now;
            scanStatus = "Opening bank";
            if (!Rs2Bank.openBank()) {
                scanStatus = currentInventoryGp > 0
                        ? "Bank not ready; using inventory GP"
                        : "Bank not ready; will retry";
                if (currentInventoryGp > 0) bankrollCheckComplete = true;
                return currentInventoryGp > 0;
            }
            lastBankOpenAttemptMillis = 0;
            bankOpenedAtMillis = now;
            scanStatus = "Bank opened; waiting for live bank snapshot";
            return false;
        }

        if (bankOpenedAtMillis == 0) bankOpenedAtMillis = now;
        if (ui.bankLiveEpoch <= 0) {
            if (now - bankOpenedAtMillis < 5_000L) {
                scanStatus = "Waiting for live bank contents";
                return false;
            }
            // An unavailable bank container must not trap a starter account
            // in an endless close/reopen loop.
            if (!Rs2Bank.closeBank()) {
                scanStatus = "Bank contents unavailable; waiting for bank to close";
                return false;
            }
            bankOpenedAtMillis = 0;
            lastBankWalkAttemptMillis = 0;
            bankrollCheckComplete = true;
            if (currentInventoryGp > 0) {
                reachedGrandExchange = false;
                scanStatus = "Bank contents unavailable; using inventory GP: "
                        + currentInventoryGp;
                return true;
            }
            scanStatus = "Bank contents unavailable; manual bank check required";
            return false;
        }
        bankOpenedAtMillis = 0;

        int bankGp = ui.bankGp;
        long amountNeeded = Math.max(0L, targetFloat - currentInventoryGp);
        int withdrawAmount = (int) Math.min((long) bankGp, Math.min(amountNeeded, Integer.MAX_VALUE));
        if (withdrawAmount <= 0) {
            if (!Rs2Bank.closeBank()) {
                scanStatus = "Bank empty; waiting for bank to close";
                return false;
            }
            bankOpenedAtMillis = 0;
            reachedGrandExchange = false;
            bankrollCheckComplete = true;
            scanStatus = currentInventoryGp > 0
                    ? "Bank empty; using available inventory GP"
                    : "No GP available in inventory or bank";
            return currentInventoryGp > 0;
        }
        if (!ui.withdrawAsItem) {
            if (now - lastBankModeAttemptMillis < 2_500L) {
                scanStatus = "Waiting for item withdrawal mode";
                return false;
            }
            lastBankModeAttemptMillis = now;
            boolean modeSet = Rs2Bank.setWithdrawAsItem();
            scanStatus = modeSet
                    ? "Bank withdrawal mode set to items; verifying"
                    : "Could not confirm item withdrawal mode; will recheck";
            return false;
        }
        pendingBankWithdrawalStartGp = currentInventoryGp;
        pendingBankWithdrawalTargetGp = currentInventoryGp + withdrawAmount;
        pendingBankWithdrawalStartedAtMillis = now;
        if (bankWithdrawalFlagPath == null) {
            pendingBankWithdrawalStartGp = 0;
            pendingBankWithdrawalTargetGp = 0;
            pendingBankWithdrawalStartedAtMillis = 0;
            scanStatus = "Bank withdrawal marker path is unavailable; refusing an untracked withdrawal";
            return false;
        }
        try {
            Path parent = bankWithdrawalFlagPath.getParent();
            if (parent != null) Files.createDirectories(parent);
            String marker = Instant.now() + "," + pendingBankWithdrawalStartGp
                    + "," + pendingBankWithdrawalTargetGp;
            Files.write(bankWithdrawalFlagPath, marker.getBytes(StandardCharsets.UTF_8),
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING,
                    StandardOpenOption.WRITE);
        } catch (IOException markerFailure) {
            pendingBankWithdrawalStartGp = 0;
            pendingBankWithdrawalTargetGp = 0;
            pendingBankWithdrawalStartedAtMillis = 0;
            scanStatus = "Could not persist bank withdrawal marker; refusing to withdraw";
            log.error("Smart Flipper could not persist bank withdrawal marker", markerFailure);
            return false;
        }
        scanStatus = "Submitting GP withdrawal: " + withdrawAmount + " GP";
        boolean withdrawalRequested = Rs2Bank.withdrawX(995, withdrawAmount);
        scanStatus = withdrawalRequested
                ? "GP withdrawal submitted; waiting for inventory confirmation"
                : "GP withdrawal not confirmed; checking inventory before any retry";
        return false;
    }

    /**
     * Wait for login, route to the GE, and open the overview before any market scan.
     * Navigation and GE interaction use Microbot's supported helpers; no screen coordinates.
     */
    private boolean ensureGrandExchangeOpen() {
        if (!sessionReady) {
            reachedGrandExchange = false;
            loggedInSinceMillis = 0;
            geOverviewSinceMillis = 0;
            lastOpenAttemptMillis = 0;
            geSnapshotValid = false;
            scanStatus = "Waiting for login";
            return false;
        }

        long now = System.currentTimeMillis();
        if (loggedInSinceMillis == 0) {
            loggedInSinceMillis = now;
            scanStatus = "Login detected; allowing client to settle";
            return false;
        }
        if (now - loggedInSinceMillis < POST_LOGIN_SETTLE_MILLIS) {
            scanStatus = "Waiting after login";
            return false;
        }
        if (navigationInProgress.get()) {
            scanStatus = "Waiting for active navigation to " + navigationTarget;
            return false;
        }

        if (Microbot.getClientThread() == null) {
            scanStatus = "Waiting for client";
            return false;
        }

        Optional<Integer> distanceToGe = Microbot.getClientThread()
                .runOnClientThreadOptional(() -> {
                    net.runelite.api.Player player = Microbot.getClient().getLocalPlayer();
                    if (player == null) return null;
                    return player.getWorldLocation()
                            .distanceTo(BankLocation.GRAND_EXCHANGE.getWorldPoint());
                });
        if (!distanceToGe.isPresent()) {
            scanStatus = "Waiting for player location";
            return false;
        }

        if (distanceToGe.get() > GE_ARRIVAL_DISTANCE_TILES) {
            geOverviewSinceMillis = 0;
            geReadyForWorkflow = false;
            // Once the player has reached the GE, never pull them back after
            // they intentionally walk away. Wait for them to return manually.
            if (reachedGrandExchange) {
                scanStatus = "Away from Grand Exchange; waiting for return";
                return false;
            }

            if (navigationInProgress.get() && "GE".equals(navigationTarget)) {
                scanStatus = "Walking to Grand Exchange";
                return false;
            }
            WalkerState walkStep = Rs2Walker.walkStep(
                    BankLocation.GRAND_EXCHANGE.getWorldPoint(), GE_ARRIVAL_DISTANCE_TILES);
            if (walkStep == WalkerState.ARRIVED) {
                scanStatus = "GE route reached; confirming arrival distance";
                return false;
            } else if (walkStep == WalkerState.MOVING) {
                scanStatus = "Walking to Grand Exchange";
                return false;
            } else if (walkStep == WalkerState.EXIT) {
                scanStatus = "Microbot walker is not ready for GE navigation";
                return false;
            } else {
                if (now - lastWalkAttemptMillis < 30_000L) {
                    scanStatus = navigationStatus.contains("UNREACHABLE") || navigationStatus.contains("EXIT")
                            ? "GE route unavailable; waiting before retry"
                            : "Travelling to Grand Exchange";
                    return false;
                }
                lastWalkAttemptMillis = now;
                requestNavigation(BankLocation.GRAND_EXCHANGE.getWorldPoint(),
                        GE_ARRIVAL_DISTANCE_TILES, "GE");
                scanStatus = "Using full Microbot route to Grand Exchange";
                return false;
            }
        }

        reachedGrandExchange = true;
        Optional<UiSnapshot> uiSnapshot = readUiSnapshot();
        if (!uiSnapshot.isPresent()) {
            scanStatus = "Waiting for GE interface state";
            return false;
        }
        UiSnapshot ui = uiSnapshot.get();
        if (ui.bankOpen) {
            Rs2Bank.closeBank();
            bankOpenedAtMillis = 0;
            scanStatus = "Closing bank before opening the Grand Exchange";
            return false;
        }
        if (ui.geOfferScreen || ui.geSetupVisible) {
            geOverviewSinceMillis = 0;
            restoreGeOverview(ui, "Returning to Grand Exchange overview");
            return false;
        }
        if (ui.geOpen) {
            if (geOverviewSinceMillis == 0) geOverviewSinceMillis = now;
            if (now - geOverviewSinceMillis < POST_GE_OPEN_SETTLE_MILLIS) {
                scanStatus = "Grand Exchange opened; waiting for interface to settle";
                return false;
            }
            scanStatus = "Grand Exchange overview ready";
            return true;
        }
        geOverviewSinceMillis = 0;
        geSnapshotValid = false;

        // The PIN helper is only called after the prompt is actually visible.
        // It uses the active Microbot profile when one is configured; otherwise
        // the overlay explains that manual PIN entry is required.
        if (ui.bankPinVisible) {
            if (now - lastPinAttemptMillis < 2_500L) {
                scanStatus = "Waiting for Bank PIN response";
                return false;
            }
            lastPinAttemptMillis = now;
            boolean pinHandled = Rs2Bank.handleBankPin();
            scanStatus = pinHandled
                    ? "Bank PIN submitted; waiting for GE interface"
                    : "Bank PIN required; enter it manually or configure the Microbot profile";
            return false;
        }

        if (now - lastOpenAttemptMillis < 10_000L) {
            scanStatus = "Waiting for GE interface confirmation";
            return false;
        }
        lastOpenAttemptMillis = now;
        Optional<Boolean> itemSelected = Microbot.getClientThread()
                .runOnClientThreadOptional(Rs2Inventory::isItemSelected);
        if (!itemSelected.isPresent()) {
            scanStatus = "Waiting for inventory selection state";
            return false;
        }
        if (itemSelected.get()) {
            Microbot.getMouse().click();
            scanStatus = "Clearing selected item before opening GE";
            return false;
        }

        Rs2NpcModel clerk = Microbot.getRs2NpcCache().query()
                .withName("Grand Exchange Clerk")
                .nearestOnClientThread();
        if (clerk == null) {
            scanStatus = "Waiting for a nearby Grand Exchange Clerk";
            return false;
        }
        boolean interacted = clerk.click("Exchange");
        scanStatus = interacted
                ? "GE clerk interacted; waiting for interface confirmation"
                : "GE clerk interaction failed; opening will retry";
        return false;
    }

    private void updateGeSlotStatus() {
        GrandExchangeReadOnlyGateway gateway = geGateway;
        if (gateway == null) {
            geSnapshotValid = false;
            geSlotStatus = "Not available";
            return;
        }
        java.util.Optional<List<GrandExchangeReadOnlyGateway.SlotSnapshot>> snapshot = gateway.snapshot();
        if (!snapshot.isPresent()) {
            geSnapshotValid = false;
            geSlotStatus = gateway.getLastSnapshotDiagnostic();
            log.warn("Smart Flipper GE snapshot unavailable: {}", geSlotStatus);
            return;
        }
        List<com.dkdkinin.smartflipper.market.OfferOwnershipReconciler.SlotObservation> observations =
                new java.util.ArrayList<>(8);
        for (GrandExchangeReadOnlyGateway.SlotSnapshot slot : snapshot.get()) {
            com.dkdkinin.smartflipper.market.OwnedOfferLedger.Side side = null;
            if (slot.isOccupied()) {
                side = slot.isSelling()
                        ? com.dkdkinin.smartflipper.market.OwnedOfferLedger.Side.SELL
                        : com.dkdkinin.smartflipper.market.OwnedOfferLedger.Side.BUY;
            }
            observations.add(new com.dkdkinin.smartflipper.market.OfferOwnershipReconciler.SlotObservation(
                    slot.getSlot(), slot.isOccupied(), slot.getItemId(), side,
                    slot.isOccupied() ? slot.getTotalQuantity() : 0,
                    slot.isOccupied() ? slot.getLimitPrice() : 0));
        }
        com.dkdkinin.smartflipper.market.OfferOwnershipReconciler.Result reconciled;
        synchronized (ownedOfferLedger) {
            reconciled = ownershipReconciler.reconcile(ownedOfferLedger, observations);
        }
        if (!reconciled.validSnapshot()) {
            geSnapshotValid = false;
            geSlotStatus = "Snapshot rejected: " + gateway.getLastSnapshotDiagnostic();
            log.warn("Smart Flipper GE snapshot rejected by ownership audit: {}", geSlotStatus);
            return;
        }
        long occupied = snapshot.get().stream()
                .filter(GrandExchangeReadOnlyGateway.SlotSnapshot::isOccupied)
                .count();
        long available = snapshot.get().stream()
                .filter(GrandExchangeReadOnlyGateway.SlotSnapshot::isAvailable)
                .count();
        long owned = reconciled.slots().stream()
                .filter(slot -> slot.status() == com.dkdkinin.smartflipper.market.OfferOwnershipReconciler.Status.OWNED_MATCH)
                .count();
        long foreign = reconciled.slots().stream()
                .filter(slot -> slot.status() == com.dkdkinin.smartflipper.market.OfferOwnershipReconciler.Status.FOREIGN_OCCUPIED)
                .count();
        long mismatched = reconciled.slots().stream()
                .filter(slot -> slot.status() == com.dkdkinin.smartflipper.market.OfferOwnershipReconciler.Status.OWNED_MISMATCH)
                .count();
        foreignOfferCount = foreign;
        mismatchedOfferCount = mismatched;
        // The gateway snapshot is the single source of truth here. Do not call
        // getAvailableSlots() a second time outside its guarded fallback path:
        // a helper exception here used to abort the whole scan before trading.
        geSnapshotValid = true;
        geSlotStatus = gateway.getLastSnapshotDiagnostic() + " | "
                + occupied + " occupied, " + available + " available"
                + "; owned " + owned + ", foreign " + foreign + ", mismatch " + mismatched;
        log.info("Smart Flipper GE slot audit: {}", geSlotStatus);
    }

    private int maxGpPerTrade() {
        // Progressive mode has no fixed bankroll tier ceiling. CapitalAwarePolicy
        // scales each order to the actual available GP and item buy limit.
        return Integer.MAX_VALUE;
    }

    private boolean maybeSchedulePendingSellMaintenance() {
        PendingSellBook book = pendingSellBook;
        GrandExchangeReadOnlyGateway gateway = geGateway;
        if (book == null || book.size() == 0 || executionPaused
                || !geSnapshotValid || gateway == null) return false;
        Optional<List<GrandExchangeReadOnlyGateway.SlotSnapshot>> snapshot = gateway.snapshot();
        if (!snapshot.isPresent()) {
            geSnapshotValid = false;
            geSlotStatus = gateway.getLastSnapshotDiagnostic();
            scanStatus = "Waiting for a fresh GE snapshot before sell maintenance.";
            return true;
        }
        long now = System.currentTimeMillis();
        List<PendingSellPosition> positions = new java.util.ArrayList<>(book.snapshot());
        positions.sort(java.util.Comparator.comparingLong(PendingSellPosition::sellPlacedAtMillis));
        for (PendingSellPosition position : positions) {
            Long retryAfter = pendingSellRetryAfterMillis.get(position.itemId());
            if (retryAfter != null && retryAfter > now) continue;
            if (retryAfter != null) pendingSellRetryAfterMillis.remove(position.itemId(), retryAfter);
            boolean due;
            if (position.slot() >= 0) {
                if (position.slot() >= snapshot.get().size()) {
                    pauseExecution("Saved sell references an invalid GE slot.");
                    return true;
                }
                GrandExchangeReadOnlyGateway.SlotSnapshot offer = snapshot.get().get(position.slot());
                if (!offer.isOccupied() || offer.getItemId() != position.itemId()
                        || !offer.isSelling()
                        || offer.getTotalQuantity() != position.remainingQuantity()
                        || offer.getLimitPrice() != position.currentSellPrice()) {
                    pauseExecution("Saved sell no longer matches GE slot " + (position.slot() + 1)
                            + "; refusing to touch an uncertain offer.");
                    return true;
                }
                boolean terminal = "SOLD".equals(offer.getState())
                        || "CANCELLED_SELL".equals(offer.getState());
                due = terminal || now - position.sellPlacedAtMillis() >= 30_000L;
            } else {
                due = now - position.sellPlacedAtMillis() >= 30_000L;
            }
            if (!due) continue;
            if (!executionInProgress.compareAndSet(false, true)) return false;
            try {
                if (executionExecutor == null || executionExecutor.isShutdown()) {
                    executionInProgress.set(false);
                    scanStatus = "Sell maintenance executor is unavailable.";
                    return false;
                }
                final long workerGeneration = sessionGeneration;
                executionWorkerGeneration = workerGeneration;
                executionFuture = executionExecutor.submit(() -> maintainPendingSell(position, workerGeneration));
                scanStatus = "Checking resting sell: " + position.itemName();
                return true;
            } catch (RuntimeException rejected) {
                executionInProgress.set(false);
                executionWorkerGeneration = -1L;
                executionFuture = null;
                pauseExecution("Could not queue pending sell maintenance: " + rejected.getMessage());
                return true;
            }
        }
        return false;
    }

    private void maintainPendingSell(PendingSellPosition position, long workerGeneration) {
        executionWorkerThread = Thread.currentThread();
        final PendingSellBook workerBook = pendingSellBook;
        final PendingSellStore workerStore = pendingSellStore;
        final GrandExchangeReadOnlyGateway workerGateway = geGateway;
        final FlipExecutionCoordinator workerCoordinator = executionCoordinator;
        final List<Opportunity> workerOpportunities = opportunities;
        final long workerLastScanMillis = lastMarketScanEpochMillis;
        boolean markerCreated = false;
        try {
            if (Thread.currentThread().isInterrupted() || workerGeneration != sessionGeneration) {
                pauseExecution("Pending-sell worker was interrupted or belongs to an expired game session.");
                return;
            }
            if (inProgressFlagPath == null) {
                pauseExecution("Pending sell execution marker path is unavailable.");
                return;
            }
            Path markerParent = inProgressFlagPath.getParent();
            if (markerParent != null) Files.createDirectories(markerParent);
            String marker = "SELL_MAINTENANCE," + Instant.now() + ","
                    + position.itemId() + "," + position.itemName();
            Files.write(inProgressFlagPath, marker.getBytes(StandardCharsets.UTF_8),
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING,
                    StandardOpenOption.WRITE);
            markerCreated = true;
            FlipExecutionCoordinator coordinator = workerCoordinator;
            if (coordinator == null || workerBook == null || workerStore == null) {
                pauseExecution("Sell maintenance coordinator is unavailable.");
                return;
            }
            List<Opportunity> buyCandidates = null;
            long freeSlots = workerGateway == null ? 0L : workerGateway.getLastSnapshot().stream()
                    .filter(slot -> !slot.isOccupied() && slot.isAvailable()).count();
            boolean noCapacityForAnotherBuy = freeSlots == 0;
            long marketScanAge = System.currentTimeMillis() - workerLastScanMillis;
            if (noCapacityForAnotherBuy) {
                buyCandidates = List.of();
            } else if (workerLastScanMillis > 0 && marketScanAge <= 60_000L) {
                buyCandidates = workerOpportunities.stream()
                        .filter(candidate -> !workerBook.containsItem(candidate.itemId()))
                        .collect(java.util.stream.Collectors.toList());
            }
            FlipExecutionCoordinator.SellMaintenanceResult result =
                    coordinator.maintainPendingSell(position, MINIMUM_NET_PROFIT_PER_ITEM, buyCandidates);
            switch (result.getStatus()) {
                case UPDATED:
                    if (result.getPosition() == null
                            || !workerBook.replace(position.itemId(), result.getPosition())) {
                        pauseExecution("Could not reconcile the updated pending sell position.");
                        return;
                    }
                    workerStore.save(workerBook.snapshot());
                    if (workerGeneration == sessionGeneration) {
                        pendingSellRetryAfterMillis.remove(position.itemId());
                        scanStatus = result.getMessage();
                    }
                    break;
                case COMPLETED:
                    workerBook.removeByItemId(position.itemId());
                    workerStore.save(workerBook.snapshot());
                    if (workerGeneration == sessionGeneration) {
                        pendingSellRetryAfterMillis.remove(position.itemId());
                        scanStatus = result.getMessage();
                    }
                    break;
                case NOT_DUE:
                case WAITING:
                    if (workerGeneration == sessionGeneration) {
                        pendingSellRetryAfterMillis.put(position.itemId(),
                                System.currentTimeMillis() + 30_000L);
                        scanStatus = result.getMessage();
                    }
                    break;
                case RECOVERY_REQUIRED:
                    pauseExecution(result.getMessage());
                    break;
                default:
                    pauseExecution("Unknown pending sell maintenance result.");
                    break;
            }
            if (workerGeneration != sessionGeneration) {
                pauseExecution("Pending-sell maintenance finished after a session change; inspect the GE before resuming.");
            } else if (markerCreated && !executionPaused) {
                Files.deleteIfExists(inProgressFlagPath);
                markerCreated = false;
            }
        } catch (IOException persistenceFailure) {
            pauseExecution("Could not persist pending sell maintenance: " + persistenceFailure.getMessage());
            log.error("Smart Flipper pending sell persistence failed", persistenceFailure);
        } catch (RuntimeException failure) {
            pauseExecution("Unexpected pending sell maintenance error: " + failure.getMessage());
            log.error("Smart Flipper pending sell maintenance failed", failure);
        } finally {
            if (executionWorkerThread == Thread.currentThread()) {
                executionWorkerThread = null;
            }
            if (executionWorkerGeneration == workerGeneration) {
                executionInProgress.set(false);
                executionWorkerGeneration = -1L;
                executionFuture = null;
            }
        }
    }

    private void maybeExecute(List<Opportunity> found) {
        FlipExecutionCoordinator coordinator = executionCoordinator;
        ExecutionHistoryWriter executionHistory = executionHistoryWriter;
        if (coordinator == null) {
            scanStatus = "Automated trading unavailable: executor is not initialized";
            return;
        }
        if (executionPaused) {
            scanStatus = "Automation paused: manual recovery required. See recovery-required.flag.";
            return;
        }
        if (!sessionReady) {
            scanStatus = "Automated trading waiting for login.";
            return;
        }
        // Confirm the interface before evaluating a slot snapshot. A closed
        // GE is a temporary readiness state, not an ownership-audit failure.
        Optional<UiSnapshot> ui = readUiSnapshot();
        if (!ui.isPresent() || !ui.get().geOpen || ui.get().geOfferScreen || ui.get().geSetupVisible) {
            geReadyForWorkflow = false;
            scanStatus = "Market scan ready; waiting for the GE overview before placing an order.";
            return;
        }
        // Foreign offers belong to the player, not this plugin. They occupy
        // their own slots but must not prevent use of other confirmed-empty slots.
        // An ownership mismatch on a slot we registered remains a hard stop.
        if (!geSnapshotValid || mismatchedOfferCount > 0) {
            scanStatus = "Automated trading blocked by GE slot audit: " + geSlotStatus;
            return;
        }
        if (geGateway == null || geGateway.getLastSnapshot().stream()
                .noneMatch(slot -> !slot.isOccupied() && slot.isAvailable())) {
            scanStatus = "No empty GE slot; waiting for an offer to finish.";
            return;
        }
        if (Microbot.getClientThread() == null) {
            scanStatus = "Client thread is not ready.";
            return;
        }

        Optional<Integer> inventoryGp = Microbot.getClientThread()
                .runOnClientThreadOptional(() -> Rs2Inventory.itemQuantity(995));
        if (!inventoryGp.isPresent() || inventoryGp.get() <= 0) {
            scanStatus = "Automated trading: no GP available in inventory.";
            return;
        }
        long budget = Math.min((long) inventoryGp.get(), maxGpPerTrade());
        FlipPlanBuilder.Plan selectedPlan = null;
        int coolingDownItems = 0;
        long now = System.currentTimeMillis();
        for (Opportunity opportunity : found) {
            if (pendingSellBook != null && pendingSellBook.containsItem(opportunity.itemId())) {
                continue;
            }
            Long cooldownUntil = noFillCooldownUntil.get(opportunity.itemId());
            if (cooldownUntil != null) {
                if (cooldownUntil > now) {
                    coolingDownItems++;
                    continue;
                }
                noFillCooldownUntil.remove(opportunity.itemId(), cooldownUntil);
            }
            Optional<FlipPlanBuilder.Plan> plan = FlipPlanBuilder.build(
                    opportunity, budget, MINIMUM_NET_PROFIT_PER_ITEM);
            if (!plan.isPresent()) continue;

            // Prefer the best expected return for the actual bankroll, then
            // use five-minute liquidity as the tie-breaker. This avoids
            // choosing a one-unit-margin item when another affordable item
            // can produce more total GP in the same order.
            FlipPlanBuilder.Plan candidate = plan.get();
            if (selectedPlan == null
                    || candidateScore(candidate) > candidateScore(selectedPlan)
                    || (candidateScore(candidate) == candidateScore(selectedPlan)
                        && candidate.estimatedTotalNetProfit() > selectedPlan.estimatedTotalNetProfit())) {
                selectedPlan = candidate;
            }
        }
        if (selectedPlan == null) {
            if (coolingDownItems > 0) {
                scanStatus = "No-fill cooldown active for " + coolingDownItems
                        + " item(s); waiting for other fundable candidates";
            } else if (!found.isEmpty()) {
                scanStatus = "Candidates found, but none fit the available GP and profit limits";
            }
            // When found is empty, retain the scanner's detailed rejection counts.
            return;
        }

        if (!executionInProgress.compareAndSet(false, true)) {
            scanStatus = "Scanning market while the current flip is active";
            return;
        }
        final FlipPlanBuilder.Plan planToExecute = selectedPlan;
        final long executionBudget = budget;
        try {
            if (executionExecutor == null || executionExecutor.isShutdown()) {
                throw new IllegalStateException("Trade executor is not available");
            }
            if (inProgressFlagPath == null) {
                throw new IllegalStateException("Execution marker path is unavailable");
            }
            Path markerParent = inProgressFlagPath.getParent();
            if (markerParent != null) Files.createDirectories(markerParent);
            String marker = Instant.now() + "," + planToExecute.opportunity().itemId()
                    + "," + planToExecute.opportunity().itemName();
            Files.write(inProgressFlagPath, marker.getBytes(StandardCharsets.UTF_8),
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING,
                    StandardOpenOption.WRITE);
            final long workerGeneration = sessionGeneration;
            executionWorkerGeneration = workerGeneration;
            executionFuture = executionExecutor.submit(() -> executePlan(planToExecute, executionBudget, workerGeneration));
            scanStatus = "Buy candidate queued: " + planToExecute.opportunity().itemName();
        } catch (IOException | RuntimeException rejected) {
            executionInProgress.set(false);
            executionWorkerGeneration = -1L;
            executionFuture = null;
            try {
                if (inProgressFlagPath != null) Files.deleteIfExists(inProgressFlagPath);
            } catch (IOException cleanupFailure) {
                pauseExecution("Could not clear an unsubmitted trade marker: " + cleanupFailure.getMessage());
            }
            scanStatus = "Could not queue automated trade: " + rejected.getMessage();
            log.error("Smart Flipper could not queue live execution", rejected);
        }
    }

    private void executePlan(FlipPlanBuilder.Plan selectedPlan, long budget, long workerGeneration) {
        executionWorkerThread = Thread.currentThread();
        FlipExecutionCoordinator coordinator = executionCoordinator;
        ExecutionHistoryWriter executionHistory = executionHistoryWriter;
        PendingSellBook workerBook = pendingSellBook;
        PendingSellStore workerStore = pendingSellStore;
        try {
            if (Thread.currentThread().isInterrupted() || workerGeneration != sessionGeneration) {
                pauseExecution("Trade worker was interrupted or belongs to an expired game session.");
                return;
            }
            if (inProgressFlagPath == null || !Files.exists(inProgressFlagPath)) {
                pauseExecution("Execution marker is missing; refusing to submit a buy offer.");
                return;
            }
            if (workerBook == null || workerStore == null) {
                pauseExecution("Pending-sell persistence is unavailable; refusing to submit.");
                return;
            }
            if (workerGeneration == sessionGeneration) {
                scanStatus = "Submitting buy offer: " + selectedPlan.opportunity().itemName();
            }
            log.info("Smart Flipper submitting buy offer: item={} id={} quantity={} limitPrice={} budget={} GP",
                    selectedPlan.opportunity().itemName(), selectedPlan.opportunity().itemId(),
                    selectedPlan.quantity(), selectedPlan.opportunity().estimatedBuyPrice(), budget);
            FlipExecutionCoordinator.ExecutionResult result = coordinator.executeOne(
                    selectedPlan, MINIMUM_NET_PROFIT_PER_ITEM);
            if (workerGeneration == sessionGeneration) {
                scanStatus = "Automated trade " + result.getStatus() + ": " + result.getMessage();
            }
            if (result.getStatus() == FlipExecutionCoordinator.Status.SELL_PENDING) {
                PendingSellPosition pending = result.getPendingSellPosition();
                if (pending == null || workerBook == null || workerStore == null
                        || !workerBook.add(pending)) {
                    pauseExecution("A completed buy could not be registered as a unique pending sell.");
                } else {
                    try {
                        // Persist the sell position before clearing the in-progress
                        // marker. A crash can therefore never orphan a known offer.
                        workerStore.save(workerBook.snapshot());
                    } catch (IOException persistenceFailure) {
                        pauseExecution("Could not persist the pending sell position: "
                                + persistenceFailure.getMessage());
                    }
                }
            }
            if (result.getStatus() == FlipExecutionCoordinator.Status.NO_FILL
                    && workerGeneration == sessionGeneration) {
                long cooldownUntil = System.currentTimeMillis() + NO_FILL_ITEM_COOLDOWN_MILLIS;
                noFillCooldownUntil.put(selectedPlan.opportunity().itemId(), cooldownUntil);
                log.info("Smart Flipper exhausted two buy attempts for {}; cooling this item down for 15 minutes",
                        selectedPlan.opportunity().itemName());
            }
            log.info("Smart Flipper execution {}: {}", result.getStatus(), result.getMessage());
            if (executionHistory != null) {
                try {
                    executionHistory.append(Instant.now(), selectedPlan.opportunity(),
                            result.getStatus().name(), result.getBoughtQuantity(),
                            result.getSoldQuantity(), result.getSpentGp(),
                            result.getNetProceedsGp(), result.getRemainingInventory(),
                            result.getMessage());
                } catch (IOException historyFailure) {
                    log.error("Could not save Smart Flipper execution history: {}",
                            historyFailure.getMessage());
                }
            }
            if (executionPaused
                    || result.getStatus() == FlipExecutionCoordinator.Status.RECOVERY_REQUIRED
                    || result.getStatus() == FlipExecutionCoordinator.Status.INVENTORY_HELD
                    || result.getStatus() == FlipExecutionCoordinator.Status.PARTIAL_UNSOLD
                    || result.getStatus() == FlipExecutionCoordinator.Status.PROFIT_FLOOR_BREACH) {
                if (!executionPaused) pauseExecution(result.getMessage());
            } else {
                if (workerGeneration != sessionGeneration) {
                    pauseExecution("Trade finished after a session change; inspect the GE and inventory before resuming.");
                } else {
                    try {
                        Files.deleteIfExists(inProgressFlagPath);
                    } catch (IOException markerFailure) {
                        pauseExecution("Could not clear execution marker after result: " + markerFailure.getMessage());
                    }
                }
            }
        } catch (RuntimeException failure) {
            pauseExecution("Unexpected execution error: " + failure.getMessage());
            log.error("Smart Flipper stopped automated execution after an unexpected error", failure);
        } finally {
            if (executionWorkerGeneration == workerGeneration) {
                executionInProgress.set(false);
                executionWorkerGeneration = -1L;
                executionFuture = null;
                executionWorkerThread = null;
            }
        }
    }

    /**
     * Balance expected profit against near-term two-sided liquidity. A high
     * margin with almost no recent trading should lose to a slightly smaller,
     * much more active market. The square-root weighting avoids volume alone
     * overwhelming the actual GP return.
     */
    private static double candidateScore(FlipPlanBuilder.Plan plan) {
        double liquidity = Math.sqrt(Math.max(1L,
                Math.min(1_000_000L, plan.opportunity().volume5m())));
        return plan.estimatedTotalNetProfit() * liquidity;
    }

    /**
     * Automatically recover only offers still present in this process's
     * positively-confirmed ownership ledger. The controller verifies slot,
     * item, side and price before aborting/collecting. A zero-fill recovery
     * can safely resume; any fill means an inventory position needs review.
     */
    private boolean attemptAutomaticRecovery() {
        persistSessionLossRecoveryIfNeeded();
        if (executionInProgress.get() || navigationInProgress.get()) {
            scanStatus = "Recovery waiting for the previous trade/navigation worker to stop";
            return false;
        }
        if (pendingSellBook != null && pendingSellBook.size() > 0) {
            scanStatus = "Recovery paused: saved sell positions must be reconciled before any offer is touched.";
            return false;
        }
        com.dkdkinin.smartflipper.market.OwnedOfferLedger ledger = ownedOfferLedger;
        GrandExchangeOwnedOfferController controller = offerController;
        if (ledger == null || controller == null || ledger.size() == 0) {
            scanStatus = "Recovery paused: no in-memory owned-offer record to verify. Inspect GE manually.";
            return false;
        }
        long now = System.currentTimeMillis();
        if (now - lastAutomaticRecoveryAttemptMillis < 15_000L) {
            scanStatus = "Recovering owned GE offer; next safe check shortly";
            return false;
        }
        lastAutomaticRecoveryAttemptMillis = now;
        if (!sessionReady) {
            scanStatus = "Recovery waiting for login";
            return false;
        }
        if (!ensureGrandExchangeOpen()) {
            scanStatus = "Recovery waiting for GE overview: " + scanStatus;
            return false;
        }
        Optional<UiSnapshot> ui = readUiSnapshot();
        if (!ui.isPresent()) {
            scanStatus = "Recovery waiting for GE interface snapshot";
            return false;
        }
        if (ui.get().geOfferScreen || ui.get().geSetupVisible) {
            restoreGeOverview(ui.get(), "Recovery returning to GE overview");
            return false;
        }
        if (geGateway == null || !geGateway.snapshot().isPresent()) {
            scanStatus = "Recovery waiting for a fresh GE slot snapshot";
            return false;
        }

        boolean anyFilled = false;
        List<com.dkdkinin.smartflipper.market.OwnedOfferLedger.OwnedOffer> owned = ledger.snapshot();
        for (com.dkdkinin.smartflipper.market.OwnedOfferLedger.OwnedOffer offer : owned) {
            GrandExchangeOwnedOfferController.Result recovered =
                    controller.cancelAndCollect(offer.slot(), offer.itemId(), offer.side());
            if (!recovered.isSuccess()) {
                scanStatus = "Recovery retry: " + recovered.getMessage();
                return false;
            }
            if (recovered.getFilledQuantity() > 0) {
                anyFilled = true;
            } else {
                noFillCooldownUntil.put(offer.itemId(),
                        System.currentTimeMillis() + NO_FILL_ITEM_COOLDOWN_MILLIS);
            }
        }
        if (ledger.size() != 0) {
            scanStatus = "Recovery incomplete: an owned offer is still tracked";
            return false;
        }
        if (anyFilled) {
            pauseExecution("Owned offer was collected, but it had partial fills. Review the returned items/GP before resuming.");
            return false;
        }

        try {
            Files.deleteIfExists(inProgressFlagPath);
            Files.deleteIfExists(recoveryFlagPath);
        } catch (IOException failure) {
            pauseExecution("Offers were safely cleared, but recovery markers could not be removed: "
                    + failure.getMessage());
            return false;
        }
        executionPaused = false;
        scanStatus = "Recovery complete: owned offer cleared and GP/items reconciled";
        log.info("Smart Flipper automatically recovered and cleared its owned no-fill offer.");
        return true;
    }

    private void pauseExecution(String reason) {
        executionPaused = true;
        scanStatus = "Automation paused for manual recovery: " + reason;
        if (recoveryFlagPath != null) {
            try {
                Path parent = recoveryFlagPath.getParent();
                if (parent != null) Files.createDirectories(parent);
                Files.write(recoveryFlagPath, reason.getBytes(StandardCharsets.UTF_8),
                        StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING,
                        StandardOpenOption.WRITE);
            } catch (IOException failure) {
                log.error("Could not persist Smart Flipper recovery flag: {}", failure.getMessage());
            }
        }
    }

    String getGeSlotStatus() {
        GrandExchangeReadOnlyGateway gateway = geGateway;
        if (gateway == null || gateway.getLastSnapshotEpochMillis() <= 0) return geSlotStatus;
        long ageSeconds = Math.max(0L,
                (System.currentTimeMillis() - gateway.getLastSnapshotEpochMillis()) / 1000L);
        return geSlotStatus + " | slot view " + ageSeconds + "s old";
    }

    List<String> getGeSlotLines() {
        GrandExchangeReadOnlyGateway gateway = geGateway;
        if (gateway == null) {
            return List.of("GE gateway unavailable");
        }
        if (gateway.getLastSnapshot().isEmpty()) {
            return List.of("SNAPSHOT UNAVAILABLE",
                    compactSnapshotDiagnostic(gateway.getLastSnapshotDiagnostic()));
        }
        List<String> lines = new java.util.ArrayList<>(8);
        for (GrandExchangeReadOnlyGateway.SlotSnapshot slot : gateway.getLastSnapshot()) {
            String prefix = (slot.getSlot() + 1) + " ";
            if (!slot.isOccupied()) {
                lines.add(prefix + (slot.isAvailable() ? "FREE" : "LOCKED"));
                continue;
            }
            String side = slot.isSelling() ? "SELL" : "BUY";
            String name = slot.getItemName() == null || slot.getItemName().isBlank()
                    ? "#" + slot.getItemId() : slot.getItemName();
            lines.add(prefix + side + " " + name + " "
                    + slot.getFilledQuantity() + "/" + slot.getTotalQuantity()
                    + " " + slot.getState());
        }
        long ageMillis = Math.max(0, System.currentTimeMillis() - gateway.getLastSnapshotEpochMillis());
        if (ageMillis > 10_000 && !lines.isEmpty()) {
            lines.set(0, lines.get(0) + " (last read " + (ageMillis / 1000) + "s ago)");
        }
        return List.copyOf(lines);
    }

    private static String compactSnapshotDiagnostic(String diagnostic) {
        if (diagnostic == null || diagnostic.isBlank()) return "No diagnostic available";
        if (diagnostic.startsWith("Game state:")) return diagnostic;
        if (diagnostic.startsWith("GE offer array has")) return diagnostic;
        if (diagnostic.startsWith("GE offer array is null")) return "GE offer array is null";
        if (diagnostic.startsWith("Client GE snapshot threw")) {
            return diagnostic.substring("Client GE snapshot threw ".length());
        }
        if (diagnostic.startsWith("Client-thread snapshot returned")) {
            return "Client thread returned no snapshot";
        }
        if (diagnostic.startsWith("Slot ")) return diagnostic;
        return diagnostic;
    }

    String getPendingSellStatus() {
        PendingSellBook book = pendingSellBook;
        if (book == null) return "0 resting / 0 held";
        List<PendingSellPosition> positions = book.snapshot();
        if (positions.isEmpty()) return "0 resting / 0 held";
        long resting = positions.stream().filter(position -> position.slot() >= 0).count();
        long held = positions.size() - resting;
        return resting + " resting / " + held + " held";
    }

    long getCurrentInventoryGp() {
        return currentInventoryGp;
    }

    List<Opportunity> getOpportunities() {
        return opportunities;
    }

    String getScanStatus() {
        Microbot.status = scanStatus;
        return scanStatus;
    }

    long getLastScanEpochMillis() {
        return lastScanEpochMillis;
    }

    @Override
    protected void shutDown() {
        if (script != null) script.shutdown();
        if (executionCoordinator != null) executionCoordinator.requestStop();

        long shutdownGeneration = sessionGeneration;
        sessionGeneration++; // invalidate scan results and prevent queued workers starting new actions

        if (scannerExecutor != null) {
            List<Runnable> cancelled = scannerExecutor.shutdownNow();
            scannerExecutor = null;
            if (!cancelled.isEmpty() && marketScanTaskGeneration == shutdownGeneration) {
                marketScanInProgress.set(false);
                marketScanCompleted = true;
                marketScanTaskGeneration = -1L;
            }
        }

        stopNavigationExecutor(shutdownGeneration, "Stopped");

        if (executionExecutor != null) {
            // shutdownNow is non-blocking. A queued task is cancelled before it
            // can touch the game; a running task keeps its busy flag until its
            // finally block exits. Buy intent is persisted before queueing.
            List<Runnable> cancelled = executionExecutor.shutdownNow();
            executionExecutor = null;
            if (!cancelled.isEmpty() && executionWorkerGeneration == shutdownGeneration) {
                executionInProgress.set(false);
                executionWorkerGeneration = -1L;
            } else if (executionInProgress.get()) {
                pauseExecution("Previous trade worker was interrupted; inspect the GE before recovery.");
            }
        }

        priceClient = null;
        historyWriter = null;
        executionHistoryWriter = null;
        geGateway = null;
        offerSubmitter = null;
        offerController = null;
        executionCoordinator = null;
        ownedOfferLedger = null;
        ownershipReconciler = null;
        geSlotStatus = "Stopped";
        currentInventoryGp = 0;
        opportunities = List.of();
        scanStatus = "Stopped";
        lastScanEpochMillis = 0;
        lastMarketScanEpochMillis = 0;
        lastWalkAttemptMillis = 0;
        lastBankWalkAttemptMillis = 0;
        lastBankOpenAttemptMillis = 0;
        lastBankModeAttemptMillis = 0;
        lastPinAttemptMillis = 0;
        lastOpenAttemptMillis = 0;
        pendingBankWithdrawalStartGp = 0;
        pendingBankWithdrawalTargetGp = 0;
        pendingBankWithdrawalStartedAtMillis = 0;
        bankOpenedAtMillis = 0;
        bankWithdrawalFlagPath = null;
        loggedInSinceMillis = 0;
        bankrollCheckComplete = false;
        geOverviewSinceMillis = 0;
        reachedGrandExchange = false;
        geSnapshotValid = false;
        foreignOfferCount = 0;
        mismatchedOfferCount = 0;
        pendingSellRetryAfterMillis.clear();
        noFillCooldownUntil.clear();
        if (!marketScanInProgress.get()) marketScanCompleted = true;
        if (!navigationInProgress.get()) {
            navigationTarget = "";
            navigationStatus = "Stopped";
        }
        sessionReady = false;
        bankrollReadyForWorkflow = false;
        geReadyForWorkflow = false;
        lastGeAuditEpochMillis = 0;
        lastProcessedScanEpochMillis = 0;
        workflowErrorAtMillis = 0;
        lastAutomaticRecoveryAttemptMillis = 0;
        overlayManager.remove(overlay);
    }}
