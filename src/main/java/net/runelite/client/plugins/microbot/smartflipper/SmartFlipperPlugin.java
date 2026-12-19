package net.runelite.client.plugins.microbot.smartflipper;

import com.google.inject.Inject;
import com.google.inject.Provides;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDescriptor;
import net.runelite.client.ui.overlay.OverlayManager;
import com.dkdkinin.smartflipper.market.FlipPlanBuilder;
import com.dkdkinin.smartflipper.market.MarketScanner;
import com.dkdkinin.smartflipper.market.Opportunity;
import com.dkdkinin.smartflipper.market.WikiPriceClient;
import net.runelite.client.plugins.microbot.Microbot;
import net.runelite.api.ChatMessageType;
import net.runelite.client.plugins.microbot.util.bank.enums.BankLocation;
import net.runelite.client.plugins.microbot.util.grandexchange.Rs2GrandExchange;
import net.runelite.client.plugins.microbot.util.inventory.Rs2Inventory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.Optional;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

@PluginDescriptor(
        name = "Smart Flipper",
        description = "Ranks OSRS Grand Exchange opportunities and can place guarded live trades.",
        tags = {"grand exchange", "flipping", "market", "prices"},
        authors = {"dkdkinin-eng"},
        version = "0.1.0",
        minClientVersion = "2.6.74",
        isExternal = true
)
public class SmartFlipperPlugin extends Plugin {
    private static final org.slf4j.Logger log =
            org.slf4j.LoggerFactory.getLogger(SmartFlipperPlugin.class);

    // Internal policy values are constants, not Config methods. RuneLite's
    // Config proxy only supports registered @ConfigItem methods.
    private static final int MAX_QUOTE_AGE_SECONDS = 180;
    private static final int MINIMUM_VOLUME_5M = 25;
    private static final double MINIMUM_RETURN_PERCENT = 1.0;
    private static final int SCAN_INTERVAL_SECONDS = 15;
    private static final int MINIMUM_NET_PROFIT_PER_ITEM = 10;
    private static final int GE_ARRIVAL_DISTANCE_TILES = 8;
    private static final long POST_LOGIN_SETTLE_MILLIS = 5_000L;
    private static final long POST_GE_OPEN_SETTLE_MILLIS = 2_500L;

    @Inject
    private SmartFlipperConfig config;

    @Inject
    private OverlayManager overlayManager;

    @Inject
    private SmartFlipperOverlay overlay;

    private ScheduledExecutorService scannerExecutor;
    private WikiPriceClient priceClient;
    private ScanHistoryWriter historyWriter;
    private ExecutionHistoryWriter executionHistoryWriter;
    private GrandExchangeReadOnlyGateway geGateway;
    private GrandExchangeOfferSubmitter offerSubmitter;
    private GrandExchangeOwnedOfferController offerController;
    private FlipExecutionCoordinator executionCoordinator;
    private com.dkdkinin.smartflipper.market.OwnedOfferLedger ownedOfferLedger;
    private com.dkdkinin.smartflipper.market.OfferOwnershipReconciler ownershipReconciler;
    private volatile String geSlotStatus = "Not checked";
    private ScheduledFuture<?> scanTask;
    private volatile List<Opportunity> opportunities = List.of();
    private volatile String scanStatus = "Waiting for first scan";
    private volatile long lastScanEpochMillis;
    private volatile long lastMarketScanEpochMillis;
    private volatile long lastWalkAttemptMillis;
    private volatile long lastOpenAttemptMillis;
    private volatile long loggedInSinceMillis;
    private volatile long geOverviewSinceMillis;
    private volatile boolean reachedGrandExchange;
    private volatile boolean executionPaused;
    private volatile boolean geSnapshotValid;
    private volatile long foreignOfferCount;
    private volatile long mismatchedOfferCount;
    private Path recoveryFlagPath;
    private Path inProgressFlagPath;

    @Provides
    SmartFlipperConfig provideConfig(ConfigManager configManager) {
        return configManager.getConfig(SmartFlipperConfig.class);
    }

    @Override
    protected void startUp() {
        overlayManager.add(overlay);
        priceClient = new WikiPriceClient("SmartFlipper/0.1.0 (github.com/dkdkinin-eng/chat)");
        Path historyDirectory = Paths.get(System.getProperty("user.home"),
                ".microbot", "smartflipper");
        recoveryFlagPath = historyDirectory.resolve("recovery-required.flag");
        inProgressFlagPath = historyDirectory.resolve("execution-in-progress.flag");
        executionPaused = Files.exists(recoveryFlagPath) || Files.exists(inProgressFlagPath);
        if (Files.exists(inProgressFlagPath) && !Files.exists(recoveryFlagPath)) {
            pauseExecution("Previous live execution was interrupted. Inspect the GE and inventory before resuming.");
        }
        historyWriter = new ScanHistoryWriter(historyDirectory, 20);
        executionHistoryWriter = new ExecutionHistoryWriter(historyDirectory, 30);
        geGateway = new GrandExchangeReadOnlyGateway();
        ownedOfferLedger = new com.dkdkinin.smartflipper.market.OwnedOfferLedger();
        ownershipReconciler = new com.dkdkinin.smartflipper.market.OfferOwnershipReconciler();
        offerSubmitter = new GrandExchangeOfferSubmitter(geGateway, ownedOfferLedger);
        offerController = new GrandExchangeOwnedOfferController(geGateway, ownedOfferLedger);
        executionCoordinator = new FlipExecutionCoordinator(geGateway, offerSubmitter,
                offerController, priceClient, MAX_QUOTE_AGE_SECONDS,
                MINIMUM_VOLUME_5M, MINIMUM_RETURN_PERCENT, 2.0);
        scannerExecutor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread thread = new Thread(r, "SmartFlipper-MarketScanner");
            thread.setDaemon(true);
            return thread;
        });
        scheduleScanner();
        if (executionPaused) {
            log.warn("Live trading paused: recovery flag exists at {}", recoveryFlagPath);
        }
        log.info("Smart Flipper started. Live trading is enabled by default; disable it to test without placing offers.");
    }

    private void scheduleScanner() {
        if (scannerExecutor == null || scannerExecutor.isShutdown()) return;
        if (scanTask != null) scanTask.cancel(false);
        // Poll client/navigation state frequently; actual market scans remain throttled.
        scanTask = scannerExecutor.scheduleWithFixedDelay(
                this::scanSafely, 5, 5, TimeUnit.SECONDS);
    }

    private void scanSafely() {
        if (config == null) {
            opportunities = List.of();
            scanStatus = "Scanner paused in settings";
            return;
        }
        try {
            if (!ensureGrandExchangeOpen()) {
                return;
            }

            Optional<Integer> inventoryGp = Microbot.getClientThread()
                    .runOnClientThreadOptional(() -> Rs2Inventory.count(995));
            if (!inventoryGp.isPresent()) {
                scanStatus = "Waiting for inventory snapshot";
                return;
            }
            long availableGp = Math.min((long) inventoryGp.get(), maxGpPerTrade());
            if (availableGp <= 0) {
                opportunities = List.of();
                scanStatus = "No GP in inventory; add coins to scan affordable items";
                return;
            }

            long now = System.currentTimeMillis();
            long scanIntervalMillis = Math.max(15, SCAN_INTERVAL_SECONDS) * 1000L;
            if (lastMarketScanEpochMillis > 0
                    && now - lastMarketScanEpochMillis < scanIntervalMillis) {
                return;
            }
            lastMarketScanEpochMillis = now;

            updateGeSlotStatus();
            java.util.Set<Integer> starterItems = StarterItemCatalog.forMode(config.capitalMode());
            sendChatbox("Scan started: " + availableGp + " GP; "
                    + config.capitalMode() + " shortlist (" + starterItems.size() + " items).");
            MarketScanner scanner = new MarketScanner(
                    priceClient,
                    MAX_QUOTE_AGE_SECONDS,
                    MINIMUM_VOLUME_5M,
                    MINIMUM_RETURN_PERCENT,
                    status -> {
                        scanStatus = status;
                        sendChatbox(status);
                    });
            List<Opportunity> found = scanner.scan(availableGp, starterItems);
            opportunities = found;
            lastScanEpochMillis = System.currentTimeMillis();
            if (historyWriter != null) {
                try {
                    historyWriter.record(found, lastScanEpochMillis);
                } catch (IOException historyFailure) {
                    log.warn("Could not save Smart Flipper scan history: {}", historyFailure.getMessage());
                }
            }
            scanStatus = found.size() + " candidate items";
            sendChatbox("Scan complete: " + found.size() + " affordable candidates.");
            int chatCandidates = Math.min(3, found.size());
            for (int i = 0; i < chatCandidates; i++) {
                Opportunity item = found.get(i);
                sendChatbox(item.itemName() + ": buy " + item.estimatedBuyPrice()
                        + " / sell " + item.estimatedSellPrice()
                        + " / net +" + item.estimatedNetProfitPerItem() + " GP each.");
            }
            if (found.isEmpty()) {
                sendChatbox("No shortlist item passed budget, freshness, volume and profit checks.");
            }
            maybeExecute(found);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            opportunities = List.of();
            scanStatus = "Scan interrupted";
        } catch (IOException | RuntimeException failure) {
            opportunities = List.of();
            scanStatus = "Market data unavailable: " + failure.getMessage();
            log.warn("Smart Flipper market scan failed: {}", failure.getMessage());
        }
    }

    /**
     * Wait for login, route to the GE, and open the overview before any market scan.
     * Navigation and GE interaction use Microbot's supported helpers; no screen coordinates.
     */
    private boolean ensureGrandExchangeOpen() {
        if (!Microbot.isLoggedIn()) {
            reachedGrandExchange = false;
            loggedInSinceMillis = 0;
            geOverviewSinceMillis = 0;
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
            // Once the player has reached the GE, never pull them back after
            // they intentionally walk away. Wait for them to return manually.
            if (reachedGrandExchange) {
                scanStatus = "Away from Grand Exchange; waiting for return";
                return false;
            }

            if (now - lastWalkAttemptMillis >= 30_000) {
                lastWalkAttemptMillis = now;
                scanStatus = "Walking to Grand Exchange";
                boolean routeStarted = Rs2GrandExchange.walkToGrandExchange();
                log.info("Grand Exchange navigation requested: {}", routeStarted);
            } else {
                scanStatus = "Travelling to Grand Exchange";
            }
            return false;
        }

        reachedGrandExchange = true;
        if (Rs2GrandExchange.isOfferScreenOpen()) {
            geOverviewSinceMillis = 0;
            scanStatus = "Waiting for Grand Exchange overview";
            return false;
        }
        if (Rs2GrandExchange.isOpen()) {
            if (geOverviewSinceMillis == 0) geOverviewSinceMillis = now;
            if (now - geOverviewSinceMillis < POST_GE_OPEN_SETTLE_MILLIS) {
                scanStatus = "Grand Exchange opened; waiting for interface to settle";
                return false;
            }
            scanStatus = "Grand Exchange overview ready";
            return true;
        }
        geOverviewSinceMillis = 0;

        // openExchange() interacts with the nearby clerk. Do not call it until
        // the player is physically within the GE arrival radius.
        if (now - lastOpenAttemptMillis >= 5_000) {
            lastOpenAttemptMillis = now;
            scanStatus = "Opening Grand Exchange";
            boolean opened = Rs2GrandExchange.openExchange();
            if (opened || Rs2GrandExchange.isOpen()) {
                geOverviewSinceMillis = now;
                scanStatus = "Grand Exchange opened; waiting for interface to settle";
                return false;
            }
        }

        scanStatus = "At Grand Exchange; waiting for overview";
        return false;
    }

    /**
     * Publish concise scanner updates in the in-game chatbox. All client API
     * access is marshalled onto the RuneLite client thread.
     */
    private void sendChatbox(String message) {
        if (message == null || message.trim().isEmpty()
                || !Microbot.isLoggedIn() || Microbot.getClientThread() == null) {
            return;
        }
        String line = "[Smart Flipper] " + message;
        if (line.length() > 150) line = line.substring(0, 147) + "...";
        final String chatLine = line;
        Microbot.getClientThread().invoke(() -> {
            net.runelite.api.Client client = Microbot.getClient();
            if (client != null) {
                client.addChatMessage(ChatMessageType.ENGINE, "", chatLine, "", false);
            }
        });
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
            geSlotStatus = "Client snapshot unavailable";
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
            geSlotStatus = "Snapshot rejected";
            return;
        }
        long occupied = reconciled.slots().stream()
                .filter(slot -> slot.status() != com.dkdkinin.smartflipper.market.OfferOwnershipReconciler.Status.AVAILABLE
                        && slot.status() != com.dkdkinin.smartflipper.market.OfferOwnershipReconciler.Status.RELEASED_EMPTY)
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
        geSnapshotValid = true;
        geSlotStatus = occupied + " occupied / " + (8 - occupied)
                + " free; owned " + owned + ", foreign " + foreign + ", mismatch " + mismatched;
    }

    private int maxGpPerTrade() {
        switch (config.capitalMode()) {
            case MEDIUM_GP: return 99_999;
            case HIGH_GP: return Integer.MAX_VALUE;
            case LOW_GP:
            default: return 9_999;
        }
    }

    private void maybeExecute(List<Opportunity> found) {
        FlipExecutionCoordinator coordinator = executionCoordinator;
        ExecutionHistoryWriter executionHistory = executionHistoryWriter;
        if (!config.liveTradingEnabled() || coordinator == null) return;
        if (executionPaused) {
            scanStatus = "Live trading paused: manual recovery required. See recovery-required.flag.";
            return;
        }
        if (!Microbot.isLoggedIn()) {
            scanStatus = "Live trading waiting for login.";
            return;
        }
        if (!geSnapshotValid || foreignOfferCount > 0 || mismatchedOfferCount > 0) {
            scanStatus = "Live trading waiting: clear foreign/mismatched GE offers and refresh slot audit.";
            return;
        }
        if (!Rs2GrandExchange.isOpen() || Rs2GrandExchange.isOfferScreenOpen()) {
            scanStatus = "Live trading waiting for the GE overview to be open.";
            return;
        }
        if (Microbot.getClientThread() == null) {
            scanStatus = "Live trading unavailable: client thread is not ready.";
            return;
        }

        Optional<Integer> inventoryGp = Microbot.getClientThread()
                .runOnClientThreadOptional(() -> Rs2Inventory.count(995));
        if (!inventoryGp.isPresent() || inventoryGp.get() <= 0) {
            scanStatus = "Live trading: no GP available in inventory.";
            return;
        }
        long budget = Math.min((long) inventoryGp.get(), maxGpPerTrade());
        FlipPlanBuilder.Plan selectedPlan = null;
        for (Opportunity opportunity : found) {
            Optional<FlipPlanBuilder.Plan> plan = FlipPlanBuilder.build(
                    opportunity, budget, MINIMUM_NET_PROFIT_PER_ITEM);
            if (plan.isPresent()) {
                selectedPlan = plan.get();
                break;
            }
        }
        if (selectedPlan == null) {
            scanStatus = "Live trading: no candidate meets capital and profit limits.";
            sendChatbox("No fundable flip meets the minimum net-profit rule.");
            return;
        }

        try {
            if (inProgressFlagPath == null) {
                scanStatus = "Live trading unavailable: execution marker path is missing.";
                return;
            }
            Path markerParent = inProgressFlagPath.getParent();
            if (markerParent != null) Files.createDirectories(markerParent);
            String marker = Instant.now() + "," + selectedPlan.opportunity().itemId()
                    + "," + selectedPlan.opportunity().itemName();
            Files.write(inProgressFlagPath, marker.getBytes(StandardCharsets.UTF_8),
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING,
                    StandardOpenOption.WRITE);

            scanStatus = "Live trading: executing one bounded flip for "
                    + selectedPlan.opportunity().itemName();
            sendChatbox("Buying " + selectedPlan.quantity() + " x "
                    + selectedPlan.opportunity().itemName() + " at "
                    + selectedPlan.opportunity().estimatedBuyPrice() + " GP each.");
            FlipExecutionCoordinator.ExecutionResult result = coordinator.executeOne(
                    selectedPlan, MINIMUM_NET_PROFIT_PER_ITEM);
            scanStatus = "Live trade " + result.getStatus() + ": " + result.getMessage();
            sendChatbox("Trade " + result.getStatus() + ": " + result.getMessage());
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
            if (result.getStatus() == FlipExecutionCoordinator.Status.RECOVERY_REQUIRED
                    || result.getStatus() == FlipExecutionCoordinator.Status.INVENTORY_HELD
                    || result.getStatus() == FlipExecutionCoordinator.Status.PARTIAL_UNSOLD
                    || result.getStatus() == FlipExecutionCoordinator.Status.PROFIT_FLOOR_BREACH) {
                pauseExecution(result.getMessage());
            } else {
                try {
                    Files.deleteIfExists(inProgressFlagPath);
                } catch (IOException markerFailure) {
                    pauseExecution("Could not clear execution marker after result: " + markerFailure.getMessage());
                }
            }
        } catch (IOException markerFailure) {
            pauseExecution("Could not persist the execution marker; refusing to continue live trading.");
            log.error("Smart Flipper could not persist its in-progress marker", markerFailure);
        } catch (RuntimeException failure) {
            pauseExecution("Unexpected execution error: " + failure.getMessage());
            log.error("Smart Flipper stopped live trading after an unexpected error", failure);
        }
    }

    private void pauseExecution(String reason) {
        executionPaused = true;
        scanStatus = "Live trading paused for manual recovery: " + reason;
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
        return geSlotStatus;
    }

    List<Opportunity> getOpportunities() {
        return opportunities;
    }

    String getScanStatus() {
        return scanStatus;
    }

    long getLastScanEpochMillis() {
        return lastScanEpochMillis;
    }

    @Override
    protected void shutDown() {
        if (executionCoordinator != null) executionCoordinator.requestStop();
        if (scannerExecutor != null) {
            if (scanTask != null) scanTask.cancel(false);
            scannerExecutor.shutdown();
            scannerExecutor = null;
            scanTask = null;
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
        opportunities = List.of();
        scanStatus = "Stopped";
        lastScanEpochMillis = 0;
        lastMarketScanEpochMillis = 0;
        lastWalkAttemptMillis = 0;
        lastOpenAttemptMillis = 0;
        loggedInSinceMillis = 0;
        geOverviewSinceMillis = 0;
        reachedGrandExchange = false;
        geSnapshotValid = false;
        foreignOfferCount = 0;
        mismatchedOfferCount = 0;
        overlayManager.remove(overlay);
    }
}
