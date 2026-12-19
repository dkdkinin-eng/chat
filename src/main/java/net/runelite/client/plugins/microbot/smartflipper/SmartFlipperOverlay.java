package net.runelite.client.plugins.microbot.smartflipper;

import com.dkdkinin.smartflipper.market.Opportunity;
import net.runelite.api.Client;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.widgets.Widget;
import net.runelite.client.plugins.microbot.Microbot;
import net.runelite.client.ui.overlay.OverlayPanel;
import net.runelite.client.ui.overlay.OverlayPosition;
import net.runelite.client.ui.overlay.components.LineComponent;
import net.runelite.client.ui.overlay.components.TitleComponent;

import javax.inject.Inject;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.Rectangle;
import java.util.List;
import java.util.Locale;

public class SmartFlipperOverlay extends OverlayPanel {
    private static final Color ACCENT = new Color(90, 190, 150);
    private static final int PANEL_WIDTH = 190;
    private static final int MAX_CANDIDATES = 2;

    private final Client client;
    private final SmartFlipperPlugin plugin;

    @Inject
    public SmartFlipperOverlay(Client client, SmartFlipperPlugin plugin) {
        super(plugin);
        this.client = client;
        this.plugin = plugin;
        // Position dynamically from the actual chatbox widget, rather than
        // snapping to a game-screen corner or the right edge of the chatbox.
        setPosition(OverlayPosition.DYNAMIC);
    }

    @Override
    public Dimension render(Graphics2D graphics) {
        panelComponent.getChildren().clear();
        panelComponent.setPreferredSize(new Dimension(PANEL_WIDTH, 0));
        panelComponent.getChildren().add(TitleComponent.builder()
                .text("SMART FLIPPER")
                .color(ACCENT)
                .build());
        panelComponent.getChildren().add(LineComponent.builder()
                .left("Status")
                .right(shortStatus(plugin.getScanStatus()))
                .build());
        panelComponent.getChildren().add(LineComponent.builder()
                .left("GE slots")
                .right(shortSlotStatus(plugin.getGeSlotStatus()))
                .build());
        panelComponent.getChildren().add(LineComponent.builder()
                .left("Pending sells")
                .right(plugin.getPendingSellStatus())
                .build());
        panelComponent.getChildren().add(LineComponent.builder()
                .left("Inventory GP")
                .right(String.format(Locale.ENGLISH, "%,d", plugin.getCurrentInventoryGp()))
                .build());
        panelComponent.getChildren().add(TitleComponent.builder()
                .text("GE SLOTS")
                .color(ACCENT)
                .build());
        for (String slotLine : plugin.getGeSlotLines()) {
            panelComponent.getChildren().add(LineComponent.builder()
                    .left(compact(slotLine, 27))
                    .build());
        }

        List<Opportunity> candidates = plugin.getOpportunities();
        int shown = Math.min(MAX_CANDIDATES, candidates.size());
        for (int i = 0; i < shown; i++) {
            Opportunity item = candidates.get(i);
            panelComponent.getChildren().add(LineComponent.builder()
                    .left(compact(item.itemName(), 18))
                    .right(String.format(Locale.ENGLISH, "+%,d", item.estimatedNetProfitPerItem()))
                    .rightColor(ACCENT)
                    .build());
        }
        if (candidates.isEmpty() && plugin.getLastScanEpochMillis() > 0) {
            panelComponent.getChildren().add(LineComponent.builder()
                    .left("No qualifying flips")
                    .build());
        }

        Dimension size = super.render(graphics);
        if (Microbot.getClientThread() == null) return null;
        java.util.Optional<Rectangle> chatboxBounds = Microbot.getClientThread()
                .runOnClientThreadOptional(() -> {
                    Widget chatbox = client.getWidget(InterfaceID.Chatbox.MES_LAYER);
                    if (chatbox == null || chatbox.isHidden()) return null;
                    Rectangle bounds = chatbox.getBounds();
                    return bounds == null || bounds.isEmpty() ? null : new Rectangle(bounds);
                });
        if (!chatboxBounds.isPresent()) return null;
        Rectangle bounds = chatboxBounds.get();
        // Keep the compact panel just above the chatbox, aligned to its left edge.
        setPreferredLocation(new Point(Math.max(0, bounds.x),
                Math.max(0, bounds.y - size.height - 3)));
        return size;
    }

    private static String shortStatus(String value) {
        if (value == null || value.isEmpty()) return "-";
        if (value.startsWith("Automation paused")) return "Recovery required";
        if (value.startsWith("Paused by client")) return "Paused by client";
        if (value.contains("foreign/mismatched")) return "GE slots need review";
        if (value.startsWith("Candidates found")) return "No fundable candidate";
        if (value.startsWith("No profitable items")) return "No profitable items";
        if (value.startsWith("GE did not open") || value.startsWith("GE closed")) return "Open GE manually";
        if (value.startsWith("Walking to Grand Exchange bank")) return "Walking to bank";
        if (value.startsWith("Travelling to Grand Exchange bank")) return "Travelling to bank";
        if (value.startsWith("Opening bank")) return "Opening bank";
        if (value.startsWith("Withdrawing ")) return "Withdrawing GP";
        if (value.startsWith("Bankroll ready")) return "Bankroll ready";
        if (value.startsWith("No GP available in inventory or bank")) return "No GP available";
        if (value.startsWith("Returning to GE overview")) return "Returning to GE";
        if (value.startsWith("Opening Grand Exchange")) return "Opening GE";
        if (value.startsWith("Submitting buy offer")) return "Submitting buy";
        if (value.startsWith("Checking resting sell")) return "Checking resting sell";
        if (value.startsWith("Market data unavailable")) return "Market data error";
        if (value.startsWith("Automated trade ")) return "Trade: " + compact(value.substring(16), 14);
        return compact(value, 20);
    }

    private static String shortSlotStatus(String value) {
        if (value == null || value.isEmpty()) return "-";
        int separator = value.indexOf(';');
        return compact(separator >= 0 ? value.substring(0, separator) : value, 20);
    }

    private static String compact(String value, int maxLength) {
        if (value == null || value.isEmpty()) return "-";
        return value.length() <= maxLength
                ? value
                : value.substring(0, Math.max(1, maxLength - 1)) + "…";
    }
}
