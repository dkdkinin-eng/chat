package com.dkdkinin.smartflipper.market;

import java.util.Optional;

/** Builds a fundable, tax-aware one-item execution plan without placing an offer. */
public final class FlipPlanBuilder {
    private FlipPlanBuilder() {}

    public static Optional<Plan> build(Opportunity opportunity, long availableGp,
                                       long minimumNetProfitPerItem) {
        if (opportunity == null || availableGp <= 0 || minimumNetProfitPerItem < 0
                || opportunity.itemId() <= 0 || opportunity.itemName() == null
                || opportunity.itemName().trim().isEmpty()
                || opportunity.estimatedBuyPrice() <= 0
                || opportunity.estimatedSellPrice() <= 0
                || opportunity.estimatedTax() < 0
                || opportunity.estimatedTax() > opportunity.estimatedSellPrice()
                || opportunity.estimatedBuyLimit() <= 0) {
            return Optional.empty();
        }

        long saleAfterTax = opportunity.estimatedSellPrice() - opportunity.estimatedTax();
        long netPerItem = saleAfterTax - opportunity.estimatedBuyPrice();
        if (netPerItem < minimumNetProfitPerItem
                || opportunity.estimatedNetProfitPerItem() < minimumNetProfitPerItem
                || opportunity.estimatedBuyPrice() > Integer.MAX_VALUE
                || opportunity.estimatedSellPrice() > Integer.MAX_VALUE) {
            return Optional.empty();
        }

        CapitalAwarePolicy.Plan capital = CapitalAwarePolicy.plan(
                availableGp, opportunity.estimatedBuyPrice(), opportunity.estimatedBuyLimit());
        if (!capital.isFundable()) return Optional.empty();

        long quantity = Math.min(capital.quantity(), Integer.MAX_VALUE);
        final long spend;
        final long expectedProfit;
        try {
            spend = Math.multiplyExact(quantity, opportunity.estimatedBuyPrice());
            expectedProfit = Math.multiplyExact(quantity, netPerItem);
        } catch (ArithmeticException overflow) {
            return Optional.empty();
        }
        if (quantity <= 0 || spend <= 0 || spend > availableGp || spend > capital.maximumSpend()) {
            return Optional.empty();
        }

        return Optional.of(new Plan(opportunity, quantity, spend, netPerItem,
                expectedProfit, capital.offerWaitSeconds()));
    }

    public static final class Plan {
        private final Opportunity opportunity;
        private final long quantity;
        private final long maximumSpend;
        private final long estimatedNetProfitPerItem;
        private final long estimatedTotalNetProfit;
        private final int initialWaitSeconds;

        private Plan(Opportunity opportunity, long quantity, long maximumSpend,
                     long estimatedNetProfitPerItem, long estimatedTotalNetProfit,
                     int initialWaitSeconds) {
            this.opportunity = opportunity;
            this.quantity = quantity;
            this.maximumSpend = maximumSpend;
            this.estimatedNetProfitPerItem = estimatedNetProfitPerItem;
            this.estimatedTotalNetProfit = estimatedTotalNetProfit;
            this.initialWaitSeconds = initialWaitSeconds;
        }

        public Opportunity opportunity() { return opportunity; }
        public long quantity() { return quantity; }
        public long maximumSpend() { return maximumSpend; }
        public long estimatedNetProfitPerItem() { return estimatedNetProfitPerItem; }
        public long estimatedTotalNetProfit() { return estimatedTotalNetProfit; }
        public int initialWaitSeconds() { return initialWaitSeconds; }
    }
}
