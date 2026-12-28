package com.tac5studios.elementseconomy.auction;

import com.tac5studios.elementseconomy.core.Economy;
import com.tac5studios.elementseconomy.messages.Msg;
import com.tac5studios.elementseconomy.ui.Button;
import com.tac5studios.elementseconomy.ui.ConfirmMenu;
import com.tac5studios.elementseconomy.ui.Icons;
import com.tac5studios.elementseconomy.ui.Menu;
import com.tac5studios.elementseconomy.ui.TextInput;
import com.tac5studios.elementsvault.Currency;
import com.tac5studios.elementseconomy.util.Players;
import net.minecraft.server.TickTask;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Items;

import java.math.BigInteger;
import java.util.List;
import java.util.Optional;

/**
 * Bid screen (3 rows, LOCKED): item · current bid · lowest next bid · your bid;
 * +1 step · +5 steps · type an amount · reset; cancel · confirm.
 * The bid is taken now and held until outbid (refunded to the collection box) or won.
 */
public final class AhBidMenu extends Menu {

    private final Listing listing;
    private final AhBrowseMenu back;
    private BigInteger bid;

    public AhBidMenu(Listing listing, AhBrowseMenu back) {
        super(3, Msg.menu("ah_menu.bid_title"));
        this.listing = listing;
        this.back = back;
        this.bid = Auctions.minBid(listing);
    }

    private BigInteger step() {
        BigInteger min = Auctions.minBid(listing);
        BigInteger base = listing.bids > 0 ? listing.topBid : listing.price;
        BigInteger step = min.subtract(base).max(BigInteger.ONE);
        // Coin currencies: steps of whole coins, so every bid the buttons make can be paid.
        return Auctions.currency(listing).map(c -> Economy.roundUp(c, step)).orElse(step);
    }

    @Override
    protected void draw() {
        for (int i = 0; i < size(); i++) set(i, Button.display(Icons.filler()));
        Economy e = Economy.get();
        Optional<Currency> cur = Auctions.currency(listing);
        if (e == null || cur.isEmpty() || !listing.openAt(System.currentTimeMillis())) {
            set(13, Button.display(Icons.named(Items.BARRIER, Msg.menu("ah_menu.gone"))));
            set(18, Button.of(Icons.named(Items.ARROW, Msg.menu("shop_menu.back")), (p, c) -> back.open(p)));
            return;
        }
        Currency c0 = cur.get();
        BigInteger min = Auctions.minBid(listing);
        if (bid.compareTo(min) < 0) bid = min;

        set(4, Button.display(listing.item.copyWithCount(Math.max(1, Math.min(64, listing.left)))));
        set(10, Button.display(Icons.named(Items.GOLD_NUGGET, Msg.menu(listing.bids > 0 ? "ah_menu.current_bid" : "ah_menu.start_bid",
                "amount", e.format(c0.of(listing.bids > 0 ? listing.topBid : listing.price))))));
        set(11, Button.display(Icons.named(Items.GOLD_INGOT, Msg.menu("ah_menu.next_bid", "amount", e.format(c0.of(min))))));
        drawBid(e, c0);
        set(14, Button.of(Icons.named(Items.LIME_DYE, Msg.menu("ah_menu.step_one", "amount", e.format(c0.of(step())))), (p, c) -> {
            bid = bid.add(step());
            refresh();
        }));
        set(15, Button.of(Icons.named(Items.GREEN_DYE, Msg.menu("ah_menu.step_five", "amount", e.format(c0.of(step().multiply(BigInteger.valueOf(5)))))), (p, c) -> {
            bid = bid.add(step().multiply(BigInteger.valueOf(5)));
            refresh();
        }));
        set(16, Button.of(Icons.named(Items.NAME_TAG, Msg.menu("ah_menu.type_amount")), (p, c) ->
                TextInput.ask(p, Msg.menu("menu.enter_price"), "", (who, text) -> {
                    c0.parse(text.trim()).ifPresentOrElse(v -> bid = v, () -> Msg.send(who, "general.bad_amount", "input", text));
                    open(who);
                }, this::open)));
        set(12, Button.of(Icons.named(Items.WATER_BUCKET, Msg.menu("ah_menu.reset")), (p, c) -> {
            bid = Auctions.minBid(listing);
            refresh();
        }));

        set(18, Button.of(Icons.named(Items.RED_STAINED_GLASS_PANE, Msg.menu("menu.no")), (p, c) -> back.open(p)));
        set(26, Button.of(Icons.named(Items.LIME_STAINED_GLASS_PANE, Msg.menu("ah_menu.confirm_bid"),
                List.of(Msg.menu("ah_menu.your_bid", "amount", e.format(c0.of(bid))), Msg.menu("ah_menu.bid_held"))), (p, c) -> {
            BigInteger amount = bid;
            ConfirmMenu.ask(p, listing.item.copyWithCount(1), List.of(Msg.menu("ah_menu.your_bid", "amount", e.format(c0.of(amount)))), who -> {
                AhTrade.bid(who, listing, amount, back::refresh);
                back.open(who);
            }, this::open);
        }));
    }

    // Only the balance hint is asynchronous. Updating it must never change a pending bid.
    private int drawId;

    @Override
    protected void onClose(ServerPlayer player) {
        drawId++;
    }

    private void drawBid(Economy e, Currency c0) {
        int current = ++drawId;
        var preview = e.previewBalance(viewer.getUUID(), c0);
        if (preview.isEmpty()) {
            showBid(e, c0, e.format(e.balance(viewer.getUUID(), c0)));
            return;
        }
        showBid(e, c0, "...");
        var server = Players.server(viewer);
        int tick = server.getTickCount();
        preview.get().whenComplete((amount, failure) -> server.schedule(new TickTask(tick, () -> {
            if (failure == null && current == drawId && Economy.get() == e && listing.openAt(System.currentTimeMillis()))
                showBid(e, c0, e.format(c0.of(amount)));
        })));
    }

    private void showBid(Economy e, Currency c0, String balance) {
        set(13, Button.display(Icons.named(Items.EMERALD, Msg.menu("ah_menu.your_bid", "amount", e.format(c0.of(bid))),
                List.of(Msg.menu("menu.balance_now", "balance", balance)))));
    }
}
