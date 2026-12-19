package com.dkdkinin.smartflipper.market;

/**
 * Durable accounting for one plugin-owned sell offer. The slot is trusted only
 * after the live GE snapshot has been reconciled against the ownership ledger.
 */
public final class PendingSellPosition {
    private final int slot;
    private final int itemId;
    private final String itemName;
    private final long remainingQuantity;
    private final long originalBoughtQuantity;
    private final long totalBuyCostGp;
    private final long actualBuyCostPerItem;
    private final long currentSellPrice;
    private final long sellPlacedAtMillis;
    private final long cumulativeSoldQuantity;
    private final long cumulativeNetProceedsGp;

    public PendingSellPosition(int slot, int itemId, String itemName,
                               long remainingQuantity, long originalBoughtQuantity,
                               long totalBuyCostGp, long actualBuyCostPerItem,
                               long currentSellPrice, long sellPlacedAtMillis,
                               long cumulativeSoldQuantity, long cumulativeNetProceedsGp) {
        if (slot < -1 || slot > 7) throw new IllegalArgumentException("slot must be -1..7");
        if (itemId <= 0) throw new IllegalArgumentException("itemId must be positive");
        if (itemName == null || itemName.trim().isEmpty()) throw new IllegalArgumentException("itemName is required");
        long reconciledQuantity;
        try {
            reconciledQuantity = Math.addExact(remainingQuantity, cumulativeSoldQuantity);
        } catch (ArithmeticException overflow) {
            throw new IllegalArgumentException("quantity accounting overflow", overflow);
        }
        if (remainingQuantity <= 0 || originalBoughtQuantity <= 0
                || reconciledQuantity != originalBoughtQuantity) {
            throw new IllegalArgumentException("remaining and sold quantities must reconcile to original buy");
        }
        long expectedUnitCost = totalBuyCostGp > 0 && originalBoughtQuantity > 0
                ? totalBuyCostGp / originalBoughtQuantity
                    + (totalBuyCostGp % originalBoughtQuantity == 0 ? 0 : 1)
                : 0;
        if (totalBuyCostGp <= 0 || actualBuyCostPerItem <= 0
                || actualBuyCostPerItem != expectedUnitCost
                || currentSellPrice < 0 || sellPlacedAtMillis < 0
                || cumulativeSoldQuantity < 0 || cumulativeNetProceedsGp < 0
                || (slot == -1 && currentSellPrice != 0)
                || (slot >= 0 && (currentSellPrice == 0 || sellPlacedAtMillis == 0))) {
            throw new IllegalArgumentException("invalid sell accounting values");
        }
        this.slot = slot;
        this.itemId = itemId;
        this.itemName = itemName;
        this.remainingQuantity = remainingQuantity;
        this.originalBoughtQuantity = originalBoughtQuantity;
        this.totalBuyCostGp = totalBuyCostGp;
        this.actualBuyCostPerItem = actualBuyCostPerItem;
        this.currentSellPrice = currentSellPrice;
        this.sellPlacedAtMillis = sellPlacedAtMillis;
        this.cumulativeSoldQuantity = cumulativeSoldQuantity;
        this.cumulativeNetProceedsGp = cumulativeNetProceedsGp;
    }

    public int slot() { return slot; }
    public int itemId() { return itemId; }
    public String itemName() { return itemName; }
    public long remainingQuantity() { return remainingQuantity; }
    public long originalBoughtQuantity() { return originalBoughtQuantity; }
    public long totalBuyCostGp() { return totalBuyCostGp; }
    public long actualBuyCostPerItem() { return actualBuyCostPerItem; }
    public long currentSellPrice() { return currentSellPrice; }
    public long sellPlacedAtMillis() { return sellPlacedAtMillis; }
    public long cumulativeSoldQuantity() { return cumulativeSoldQuantity; }
    public long cumulativeNetProceedsGp() { return cumulativeNetProceedsGp; }

    public PendingSellPosition reoffer(int newSlot, long newPrice, long placedAtMillis,
                                       long newlySoldQuantity, long newlyReceivedNetGp) {
        if (newSlot < -1 || newSlot > 7 || newlySoldQuantity < 0
                || newlySoldQuantity > remainingQuantity || newlyReceivedNetGp < 0
                || (newSlot == -1 && newPrice != 0)
                || (newSlot >= 0 && (newPrice <= 0 || placedAtMillis <= 0))) {
            throw new IllegalArgumentException("collection does not reconcile with remaining quantity");
        }
        long nextSold = Math.addExact(cumulativeSoldQuantity, newlySoldQuantity);
        long nextProceeds = Math.addExact(cumulativeNetProceedsGp, newlyReceivedNetGp);
        long nextRemaining = remainingQuantity - newlySoldQuantity;
        if (nextRemaining == 0) return null;
        return new PendingSellPosition(newSlot, itemId, itemName, nextRemaining,
                originalBoughtQuantity, totalBuyCostGp, actualBuyCostPerItem,
                newPrice, placedAtMillis, nextSold, nextProceeds);
    }
}
