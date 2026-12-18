package net.runelite.client.plugins.microbot.smartflipper;

import com.dkdkinin.smartflipper.market.Opportunity;
import net.runelite.client.ui.overlay.OverlayPanel;
import net.runelite.client.ui.overlay.OverlayPosition;
import net.runelite.client.ui.overlay.components.LineComponent;
import net.runelite.client.ui.overlay.components.TitleComponent;

import javax.inject.Inject;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics2D;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public class SmartFlipperOverlay extends OverlayPanel {
    private static final Color TITLE_COLOR = Color.CYAN;
    private final SmartFlipperPlugin plugin;
    private final SmartFlipperConfig config;

    @Inject
    public SmartFlipperOverlay(SmartFlipperPlugin plugin, SmartFlipperConfig config) {
        super(plugin);
        this.plugin = plugin;
        this.config = config;
        setPosition(OverlayPosition.TOP_LEFT);
    }

    @Override
    public Dimension render(Graphics2D graphics) {
        if (config == null || !config.showOverlay()) {
            return null;
        }

        panelComponent.getChildren().clear();
        panelComponent.setPreferredSize(new Dimension(270, 0));
        panelComponent.getChildren().add(TitleComponent.builder()
                .text("Smart Flipper · Indicative")
                .color(TITLE_COLOR)
                .build());
        panelComponent.getChildren().add(LineComponent.builder()
                .left("Status")
                .right(plugin.getScanStatus())
                .build());
        panelComponent.getChildren().add(LineComponent.builder()
                .left("GE slots (read-only)")
                .right(plugin.getGeSlotStatus())
                .build());

        long lastScan = plugin.getLastScanEpochMillis();
        if (lastScan > 0) {
            String time = new SimpleDateFormat("HH:mm:ss", Locale.ENGLISH).format(new Date(lastScan));
            panelComponent.getChildren().add(LineComponent.builder()
                    .left("Updated")
                    .right(time)
                    .build());
        }

        List<Opportunity> candidates = plugin.getOpportunities();
        int shown = Math.min(5, candidates.size());
        for (int i = 0; i < shown; i++) {
            Opportunity opportunity = candidates.get(i);
            String profit = String.format(Locale.ENGLISH, "+%,d gp (%.1f%%)",
                    opportunity.estimatedNetProfitPerItem(), opportunity.estimatedReturnPercent());
            panelComponent.getChildren().add(LineComponent.builder()
                    .left(opportunity.itemName())
                    .right(profit)
                    .rightColor(Color.GREEN)
                    .build());
            panelComponent.getChildren().add(LineComponent.builder()
                    .left("  Buy / sell reference")
                    .right(String.format(Locale.ENGLISH, "%,d / %,d",
                            opportunity.estimatedBuyPrice(), opportunity.estimatedSellPrice()))
                    .build());
            panelComponent.getChildren().add(LineComponent.builder()
                    .left("  5m balanced volume / limit")
                    .right(String.format(Locale.ENGLISH, "%,d / %,d",
                            opportunity.volume5m(), opportunity.estimatedBuyLimit()))
                    .build());
            panelComponent.getChildren().add(LineComponent.builder()
                    .left("  Oldest quote")
                    .right(opportunity.quoteAgeSeconds() + "s")
                    .build());
        }
        if (candidates.isEmpty()) {
            panelComponent.getChildren().add(LineComponent.builder()
                    .left("No qualifying items")
                    .build());
        }
        return super.render(graphics);
    }
}
