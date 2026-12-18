package net.runelite.client.plugins.microbot.smartflipper;

import com.google.inject.Inject;
import com.google.inject.Provides;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.events.ConfigChanged;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDescriptor;
import net.runelite.client.ui.overlay.OverlayManager;
import com.dkdkinin.smartflipper.market.MarketScanner;
import com.dkdkinin.smartflipper.market.Opportunity;
import com.dkdkinin.smartflipper.market.WikiPriceClient;

import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

@PluginDescriptor(
        name = "Smart Flipper",
        description = "Ranks OSRS Grand Exchange opportunities using public market data.",
        tags = {"grand exchange", "flipping", "market", "prices"},
        authors = {"dkdkinin-eng"},
        version = "0.1.0",
        minClientVersion = "2.6.74",
        isExternal = true
)
public class SmartFlipperPlugin extends Plugin {
    private static final org.slf4j.Logger log =
            org.slf4j.LoggerFactory.getLogger(SmartFlipperPlugin.class);

    @Inject
    private SmartFlipperConfig config;

    @Inject
    private OverlayManager overlayManager;

    @Inject
    private SmartFlipperOverlay overlay;

    private ScheduledExecutorService scannerExecutor;
    private WikiPriceClient priceClient;
    private ScanHistoryWriter historyWriter;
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
        historyWriter = new ScanHistoryWriter(historyDirectory, 20);
        geGateway = new GrandExchangeReadOnlyGateway();
        ownedOfferLedger = new com.dkdkinin.smartflipper.market.OwnedOfferLedger();
        ownershipReconciler = new com.dkdkinin.smartflipper.market.OfferOwnershipReconciler();
        offerSubmitter = new GrandExchangeOfferSubmitter(geGateway, ownedOfferLedger);
        offerController = new GrandExchangeOwnedOfferController(geGateway, ownedOfferLedger);
        executionCoordinator = new FlipExecutionCoordinator(geGateway, offerSubmitter,
                offerController, priceClient, config.maxQuoteAgeSeconds(),
                config.minimumVolume5m(), config.minimumReturnPercent(), 2.0);
        scannerExecutor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread thread = new Thread(r, "SmartFlipper-MarketScanner");
            thread.setDaemon(true);
            return thread;
        });
        scheduleScanner();
        log.info("Smart Flipper started in scan-only mode. No Grand Exchange offers will be placed.");
    }

    private void scheduleScanner() {
        if (scannerExecutor == null || scannerExecutor.isShutdown()) return;
        if (scanTask != null) scanTask.cancel(false);
        scanTask = scannerExecutor.scheduleWithFixedDelay(
                this::scanSafely, 5, Math.max(15, config.scanIntervalSeconds()), TimeUnit.SECONDS);
    }

    @Subscribe
    public void onConfigChanged(ConfigChanged event) {
        if ("smartflipper".equals(event.getGroup()) && "scanIntervalSeconds".equals(event.getKey())) {
            scheduleScanner();
        }
    }

    private void scanSafely() {
        if (config == null || !config.scanEnabled()) {
            opportunities = List.of();
            scanStatus = "Scanner paused in settings";
            return;
        }
        try {
            updateGeSlotStatus();
            MarketScanner scanner = new MarketScanner(
                    priceClient,
                    config.maxQuoteAgeSeconds(),
                    config.minimumVolume5m(),
                    config.minimumReturnPercent());
            List<Opportunity> found = scanner.scan();
            opportunities = found;
            lastScanEpochMillis = System.currentTimeMillis();
            if (config.recordScanHistory() && historyWriter != null) {
                try {
                    historyWriter.record(found, lastScanEpochMillis);
                } catch (IOException historyFailure) {
                    log.warn("Could not save Smart Flipper scan history: {}", historyFailure.getMessage());
                }
            }
            scanStatus = found.size() + " candidate items";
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

    private void updateGeSlotStatus() {
        GrandExchangeReadOnlyGateway gateway = geGateway;
        if (gateway == null) {
            geSlotStatus = "Not available";
            return;
        }
        java.util.Optional<List<GrandExchangeReadOnlyGateway.SlotSnapshot>> snapshot = gateway.snapshot();
        if (!snapshot.isPresent()) {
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
        geSlotStatus = occupied + " occupied / " + (8 - occupied)
                + " free; owned " + owned + ", foreign " + foreign + ", mismatch " + mismatched;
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
        if (scannerExecutor != null) {
            scannerExecutor.shutdownNow();
            scannerExecutor = null;
            scanTask = null;
        }
        priceClient = null;
        historyWriter = null;
        geGateway = null;
        offerSubmitter = null;
        offerController = null;
        executionCoordinator = null;
        if (ownedOfferLedger != null) {
            synchronized (ownedOfferLedger) {
                ownedOfferLedger.clear();
            }
        }
        ownedOfferLedger = null;
        ownershipReconciler = null;
        geSlotStatus = "Stopped";
        opportunities = List.of();
        scanStatus = "Stopped";
        lastScanEpochMillis = 0;
        overlayManager.remove(overlay);
    }
}
