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
            MarketScanner scanner = new MarketScanner(
                    priceClient,
                    config.maxQuoteAgeSeconds(),
                    config.minimumVolume5m(),
                    config.minimumReturnPercent());
            List<Opportunity> found = scanner.scan();
            opportunities = found;
            updateGeSlotStatus();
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
            geSlotStatus = "Unavailable / logged out";
            return;
        }
        long occupied = snapshot.get().stream()
                .filter(GrandExchangeReadOnlyGateway.SlotSnapshot::isOccupied)
                .count();
        geSlotStatus = occupied + " occupied / " + (8 - occupied) + " free";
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
        geSlotStatus = "Stopped";
        opportunities = List.of();
        scanStatus = "Stopped";
        lastScanEpochMillis = 0;
        overlayManager.remove(overlay);
    }
}
