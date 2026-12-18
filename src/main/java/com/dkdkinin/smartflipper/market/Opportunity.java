package com.dkdkinin.smartflipper.market;

/** An estimated flip. Values are estimates, not guaranteed executable prices. */
public final class Opportunity {
    private final int itemId;
    private final String itemName;
    private final long estimatedBuyPrice;
    private final long estimatedSellPrice;
    private final long estimatedTax;
    private final long estimatedNetProfitPerItem;
    private final double estimatedReturnPercent;
    private final long estimatedBuyLimit;
    private final long volume5m;
    private final long quoteAgeSeconds;

    public Opportunity(int itemId, String itemName, long estimatedBuyPrice,
                       long estimatedSellPrice, long estimatedTax,
                       long estimatedNetProfitPerItem, double estimatedReturnPercent,
                       long estimatedBuyLimit, long volume5m, long quoteAgeSeconds) {
        this.itemId = itemId;
        this.itemName = itemName;
        this.estimatedBuyPrice = estimatedBuyPrice;
        this.estimatedSellPrice = estimatedSellPrice;
        this.estimatedTax = estimatedTax;
        this.estimatedNetProfitPerItem = estimatedNetProfitPerItem;
        this.estimatedReturnPercent = estimatedReturnPercent;
        this.estimatedBuyLimit = estimatedBuyLimit;
        this.volume5m = volume5m;
        this.quoteAgeSeconds = quoteAgeSeconds;
    }

    public int itemId() { return itemId; }
    public String itemName() { return itemName; }
    public long estimatedBuyPrice() { return estimatedBuyPrice; }
    public long estimatedSellPrice() { return estimatedSellPrice; }
    public long estimatedTax() { return estimatedTax; }
    public long estimatedNetProfitPerItem() { return estimatedNetProfitPerItem; }
    public double estimatedReturnPercent() { return estimatedReturnPercent; }
    public long estimatedBuyLimit() { return estimatedBuyLimit; }
    public long volume5m() { return volume5m; }
    public long quoteAgeSeconds() { return quoteAgeSeconds; }
}
