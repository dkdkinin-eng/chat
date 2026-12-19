package net.runelite.client.plugins.microbot.smartflipper;

import net.runelite.client.plugins.microbot.Microbot;
import javax.inject.Inject;
import net.runelite.client.plugins.microbot.statemachine.StateMachineScript;
import net.runelite.client.plugins.microbot.statemachine.Transition;

import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Owns Smart Flipper's top-level lifecycle.
 *
 * Game actions are delegated to the plugin's small workflow operations. Market
 * HTTP work and the buy/sell transaction worker remain isolated from this
 * state-machine thread; neither may compete with the state machine for GE UI
 * ownership.
 */
public final class SmartFlipperScript extends StateMachineScript<SmartFlipperScript.State> {
    private static final long LOOP_DELAY_MILLIS = 600L;
    private SmartFlipperPlugin plugin;

    @Inject
    public SmartFlipperScript() {
        // Runtime plugin context is attached by SmartFlipperPlugin.startUp().
    }

    enum State {
        WAITING_FOR_LOGIN,
        PREPARING_BANKROLL,
        OPENING_GE,
        AUDITING_GE,
        SCANNING_MARKET,
        PROCESSING_CANDIDATES,
        WAITING_FOR_TRADE,
        RECOVERY,
        ERROR
    }

    void attach(SmartFlipperPlugin plugin) {
        if (plugin == null) throw new IllegalArgumentException("plugin is required");
        if (this.plugin != null && this.plugin != plugin) {
            throw new IllegalStateException("SmartFlipperScript is already attached to another plugin instance");
        }
        this.plugin = plugin;
    }

    @Override
    protected State initialState() {
        return State.WAITING_FOR_LOGIN;
    }

    @Override
    protected List<Transition<State>> defineTransitions() {
        return List.of(
                Transition.<State>from(State.WAITING_FOR_LOGIN)
                        .when(() -> plugin.isSessionReady() && plugin.isExecutionPaused(), "sessionReady && executionPaused")
                        .because("Recovery must be resolved before normal trading")
                        .goTo(State.RECOVERY),
                Transition.<State>from(State.WAITING_FOR_LOGIN)
                        .when(() -> plugin.isSessionReady() && plugin.isExecutionInProgress(), "sessionReady && executionInProgress")
                        .because("Resume monitoring an interrupted transaction worker")
                        .goTo(State.WAITING_FOR_TRADE),
                Transition.<State>from(State.WAITING_FOR_LOGIN)
                        .when(plugin::isSessionReady, "sessionReady")
                        .because("Logged-in player and world location are ready")
                        .goTo(State.PREPARING_BANKROLL),

                Transition.<State>from(State.PREPARING_BANKROLL)
                        .when(() -> !plugin.isSessionReady(), "!sessionReady")
                        .because("Session is no longer ready")
                        .goTo(State.WAITING_FOR_LOGIN),
                Transition.<State>from(State.PREPARING_BANKROLL)
                        .when(plugin::isExecutionPaused, "executionPaused")
                        .because("Execution recovery is required")
                        .goTo(State.RECOVERY),
                Transition.<State>from(State.PREPARING_BANKROLL)
                        .when(() -> plugin.hasInventoryGpForScan() && plugin.isMarketScanDue()
                                && !plugin.isMarketScanInProgress(),
                                "hasInventoryGpForScan && marketScanDue && !marketScanInProgress")
                        .because("Discover affordable items while bank preparation continues")
                        .goTo(State.SCANNING_MARKET),
                Transition.<State>from(State.PREPARING_BANKROLL)
                        .when(plugin::isBankrollReady, "bankrollReady")
                        .because("Inventory float is ready or pending sells need management")
                        .goTo(State.OPENING_GE),

                Transition.<State>from(State.OPENING_GE)
                        .when(() -> !plugin.isSessionReady(), "!sessionReady")
                        .because("Session is no longer ready")
                        .goTo(State.WAITING_FOR_LOGIN),
                Transition.<State>from(State.OPENING_GE)
                        .when(plugin::isExecutionPaused, "executionPaused")
                        .because("Execution recovery is required")
                        .goTo(State.RECOVERY),
                Transition.<State>from(State.OPENING_GE)
                        .when(() -> plugin.isMarketScanDue() && !plugin.isMarketScanInProgress(),
                                "marketScanDue && !marketScanInProgress")
                        .because("Market discovery can run while the GE is opening")
                        .goTo(State.SCANNING_MARKET),
                Transition.<State>from(State.OPENING_GE)
                        .when(plugin::isExecutionInProgress, "executionInProgress")
                        .because("The trade worker exclusively owns GE interactions")
                        .goTo(State.WAITING_FOR_TRADE),
                Transition.<State>from(State.OPENING_GE)
                        .when(plugin::isGeReady, "geReady")
                        .because("GE overview is confirmed and settled")
                        .goTo(State.AUDITING_GE),

                Transition.<State>from(State.AUDITING_GE)
                        .when(() -> !plugin.isSessionReady(), "!sessionReady")
                        .because("Session is no longer ready")
                        .goTo(State.WAITING_FOR_LOGIN),
                Transition.<State>from(State.AUDITING_GE)
                        .when(plugin::isExecutionPaused, "executionPaused")
                        .because("Execution recovery is required")
                        .goTo(State.RECOVERY),
                Transition.<State>from(State.AUDITING_GE)
                        .when(plugin::isExecutionInProgress, "executionInProgress")
                        .because("Pending offer maintenance has started")
                        .goTo(State.WAITING_FOR_TRADE),
                Transition.<State>from(State.AUDITING_GE)
                        .when(() -> !plugin.isGeReady(), "!geReady")
                        .because("GE overview is no longer confirmed")
                        .goTo(State.OPENING_GE),
                Transition.<State>from(State.AUDITING_GE)
                        .when(plugin::hasUnprocessedMarketData, "hasUnprocessedMarketData")
                        .because("Fresh market results are ready for candidate evaluation")
                        .goTo(State.PROCESSING_CANDIDATES),
                Transition.<State>from(State.AUDITING_GE)
                        .when(() -> plugin.isMarketScanDue() && !plugin.isMarketScanInProgress(),
                                "marketScanDue && !marketScanInProgress")
                        .because("Market data refresh is due")
                        .goTo(State.SCANNING_MARKET),

                Transition.<State>from(State.SCANNING_MARKET)
                        .when(() -> !plugin.isSessionReady(), "!sessionReady")
                        .because("Session is no longer ready")
                        .goTo(State.WAITING_FOR_LOGIN),
                Transition.<State>from(State.SCANNING_MARKET)
                        .when(plugin::isExecutionPaused, "executionPaused")
                        .because("Execution recovery is required")
                        .goTo(State.RECOVERY),
                Transition.<State>from(State.SCANNING_MARKET)
                        .when(() -> plugin.isMarketScanComplete() && plugin.isExecutionInProgress(),
                                "marketScanComplete && executionInProgress")
                        .because("Market refresh finished while a trade is active")
                        .goTo(State.WAITING_FOR_TRADE),
                Transition.<State>from(State.SCANNING_MARKET)
                        .when(() -> plugin.isMarketScanComplete() && plugin.hasUnprocessedMarketData(),
                                "marketScanComplete && hasUnprocessedMarketData")
                        .because("Market scan produced fresh results")
                        .goTo(State.PROCESSING_CANDIDATES),
                Transition.<State>from(State.SCANNING_MARKET)
                        .when(() -> plugin.isMarketScanComplete() && !plugin.isBankrollReady(),
                                "marketScanComplete && !bankrollReady")
                        .because("Return to bankroll preparation after a scan without usable candidates")
                        .goTo(State.PREPARING_BANKROLL),
                Transition.<State>from(State.SCANNING_MARKET)
                        .when(plugin::isMarketScanComplete, "marketScanComplete")
                        .because("Scan finished without new candidate data")
                        .goTo(State.OPENING_GE),

                Transition.<State>from(State.PROCESSING_CANDIDATES)
                        .when(() -> !plugin.isSessionReady(), "!sessionReady")
                        .because("Session is no longer ready")
                        .goTo(State.WAITING_FOR_LOGIN),
                Transition.<State>from(State.PROCESSING_CANDIDATES)
                        .when(plugin::isExecutionPaused, "executionPaused")
                        .because("Execution recovery is required")
                        .goTo(State.RECOVERY),
                Transition.<State>from(State.PROCESSING_CANDIDATES)
                        .when(plugin::isExecutionInProgress, "executionInProgress")
                        .because("A buy or sell worker now owns the GE")
                        .goTo(State.WAITING_FOR_TRADE),
                Transition.<State>from(State.PROCESSING_CANDIDATES)
                        .when(() -> !plugin.isBankrollReady(), "!bankrollReady")
                        .because("Finish bankroll preparation before opening the GE for execution")
                        .goTo(State.PREPARING_BANKROLL),
                Transition.<State>from(State.PROCESSING_CANDIDATES)
                        .when(() -> !plugin.isGeReady(), "!geReady")
                        .because("Candidate data is retained until GE is ready")
                        .goTo(State.OPENING_GE),
                Transition.<State>from(State.PROCESSING_CANDIDATES)
                        .when(plugin::isGeReady, "geReady")
                        .because("Candidate evaluation completed; resume GE monitoring")
                        .goTo(State.AUDITING_GE),

                Transition.<State>from(State.WAITING_FOR_TRADE)
                        .when(() -> !plugin.isSessionReady(), "!sessionReady")
                        .because("Session is no longer ready")
                        .goTo(State.WAITING_FOR_LOGIN),
                Transition.<State>from(State.WAITING_FOR_TRADE)
                        .when(plugin::isExecutionPaused, "executionPaused")
                        .because("Trade worker requested recovery")
                        .goTo(State.RECOVERY),
                Transition.<State>from(State.WAITING_FOR_TRADE)
                        .when(() -> plugin.isMarketScanDue() && !plugin.isMarketScanInProgress(),
                                "marketScanDue && !marketScanInProgress")
                        .because("Refresh market data without touching the active GE offer")
                        .goTo(State.SCANNING_MARKET),
                Transition.<State>from(State.WAITING_FOR_TRADE)
                        .when(() -> !plugin.isExecutionInProgress(), "!executionInProgress")
                        .because("Trade worker finished; audit the GE before another order")
                        .goTo(State.OPENING_GE),

                Transition.<State>from(State.RECOVERY)
                        .when(() -> !plugin.isSessionReady(), "!sessionReady")
                        .because("Recovery waits for a ready game session")
                        .goTo(State.WAITING_FOR_LOGIN),
                Transition.<State>from(State.RECOVERY)
                        .when(() -> !plugin.isExecutionPaused() && !plugin.isBankrollReady(),
                                "!executionPaused && !bankrollReady")
                        .because("Recovery completed; prepare bankroll before opening GE")
                        .goTo(State.PREPARING_BANKROLL),
                Transition.<State>from(State.RECOVERY)
                        .when(() -> !plugin.isExecutionPaused(), "!executionPaused")
                        .because("Recovery completed; restart normal workflow")
                        .goTo(State.OPENING_GE),

                Transition.<State>from(State.ERROR)
                        .when(() -> !plugin.isSessionReady(), "!sessionReady")
                        .because("Wait for a ready session after workflow error")
                        .goTo(State.WAITING_FOR_LOGIN),
                Transition.<State>from(State.ERROR)
                        .when(plugin::isExecutionPaused, "executionPaused")
                        .because("Workflow error requires recovery")
                        .goTo(State.RECOVERY),
                Transition.<State>from(State.ERROR)
                        .when(plugin::isWorkflowErrorCooldownElapsed, "workflowErrorCooldownElapsed")
                        .because("Retry workflow after transient error cooldown")
                        .goTo(State.PREPARING_BANKROLL)
        );
    }

    @Override
    protected void onState(State state) {
        switch (state) {
            case WAITING_FOR_LOGIN:
                plugin.onWorkflowWaitingForLogin();
                break;
            case PREPARING_BANKROLL:
                plugin.prepareBankrollStep();
                break;
            case OPENING_GE:
                plugin.openGrandExchangeStep();
                break;
            case AUDITING_GE:
                plugin.auditGrandExchangeStep();
                break;
            case SCANNING_MARKET:
                plugin.startMarketScanStep();
                break;
            case PROCESSING_CANDIDATES:
                plugin.processCandidatesStep();
                break;
            case WAITING_FOR_TRADE:
                plugin.waitForTradeStep();
                break;
            case RECOVERY:
                plugin.recoveryStep();
                break;
            case ERROR:
                plugin.workflowErrorIdleStep();
                break;
            default:
                throw new IllegalStateException("Unhandled Smart Flipper state: " + state);
        }
    }

    @Override
    protected State onError(State state, Exception error) {
        plugin.recordWorkflowError(state.name(), error);
        return State.ERROR;
    }

    public boolean run(SmartFlipperConfig config) {
        plugin.setWorkflowStatus("Waiting for login");
        mainScheduledFuture = scheduledExecutorService.scheduleWithFixedDelay(() -> {
            try {
                plugin.refreshSessionReadySnapshot();
                step();
            } catch (Exception error) {
                Microbot.log("Smart Flipper state-machine tick failed: " + error.getMessage(), java.util.logging.Level.SEVERE, error);
                plugin.recordWorkflowError("TICK", error);
            }
        }, 0, LOOP_DELAY_MILLIS, TimeUnit.MILLISECONDS);
        return true;
    }

    @Override
    protected boolean runsWhileLoggedOut() {
        // Required so the state machine can observe logout/world-hop transitions
        // and reset session-scoped state. Every game action is guarded by the
        // plugin's client-thread readiness snapshot.
        return true;
    }

    @Override
    public void shutdown() {
        super.shutdown();
    }
}
