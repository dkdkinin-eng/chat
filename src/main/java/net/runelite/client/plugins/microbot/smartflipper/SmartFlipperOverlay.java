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
import java.util.List;
import java.util.Locale;

public class SmartFlipperOverlay extends OverlayPanel {
    private static final Color ACCENT = new Color(90, 190, 150);
    private final SmartFlipperPlugin plugin;
    private final SmartFlipperConfig config;

    @Inject
    public SmartFlipperOverlay(SmartFlipperPlugin plugin, SmartFlipperConfig config) {
        super(plugin);
        this.plugin = plugin;
        this.config = config;
        setPosition(OverlayPosition.ABOVE_CHATBOX_RIGHT);
    }

    @Override
    public Dimension render(Graphics2D graphics) {
        panelComponent.getChildren().clear();
        panelComponent.setPreferredSize(new Dimension(285, 0));
        panelComponent.getChildren().add(TitleComponent.builder()
                .text("SMART FLIPPER")
                .color(ACCENT)
                .build());
        panelComponent.getChildren().add(LineComponent.builder()
                .left("Status")
                .right(plugin.getScanStatus())
                .build());
        panelComponent.getChildren().add(LineComponent.builder()
                .left("Mode")
                .right(config.capitalMode().toString())
                .build());
        panelComponent.getChildren().add(LineComponent.builder()
                .left("Inventory GP")
                .right(String.format(Locale.ENGLISH, "%,d", plugin.getCurrentInventoryGp()))
                .build());
        panelComponent.getChildren().add(LineComponent.builder()
                .left("GE slots")
                .right(plugin.getGeSlotStatus())
                .build());

        List<Opportunity> candidates = plugin.getOpportunities();
        int shown = Math.min(5, candidates.size());
        for (int i = 0; i < shown; i++) {
            Opportunity item = candidates.get(i);
            panelComponent.getChildren().add(LineComponent.builder()
                    .left(item.itemName())
                    .right(String.format(Locale.ENGLISH, "+%,d gp", item.estimatedNetProfitPerItem()))
                    .rightColor(ACCENT)
                    .build());
            panelComponent.getChildren().add(LineComponent.builder()
                    .left(String.format(Locale.ENGLISH, "Buy %,d  Sell %,d",
                            item.estimatedBuyPrice(), item.estimatedSellPrice()))
                    .build());
        }
        if (candidates.isEmpty() && plugin.getLastScanEpochMillis() > 0) {
            panelComponent.getChildren().add(LineComponent.builder()
                    .left("No qualifying flips")
                    .build());
        }
        return super.render(graphics);
    }
}
