package com.tac5studios.elementseconomy.auction;

import com.google.gson.JsonObject;
import com.tac5studios.elementseconomy.ElementsEconomy;
import com.tac5studios.elementseconomy.core.Economy;
import com.tac5studios.elementseconomy.storage.Storage;
import com.tac5studios.elementseconomy.storage.StorageConvert;
import com.tac5studios.elementsvault.Cause;
import com.tac5studios.elementsvault.Money;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.server.ServerLifecycleHooks;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.IntConsumer;
import java.util.function.IntSupplier;

/** Serialize auction mutations across the ledger and two independently saved collections.
 * Never infer delivery from a ledger commit or replay an uncertain collection. */
public final class AuctionPayments {
    private static final AuctionJournal JOURNAL = new AuctionJournal(FMLPaths.GAMEDIR.get().resolve("elements_economy/auction-audit"));
    private static final Path PENDING = JOURNAL.pending();
    private static boolean locked;
    private static boolean review;

    private AuctionPayments() {}

    static void start() {
        locked = review = !Files.notExists(PENDING) || !Storage.get().auctionDataAvailable();
        if (locked) ElementsEconomy.LOGGER.error("Auctions suspended. Check storage errors and reconcile any {} before restarting.", PENDING);
    }

    public static boolean busy() {
        return locked;
    }

    static boolean blocked(ServerPlayer player) {
        if (!busy() && !StorageConvert.running() && Storage.running() && Storage.get().auctionDataAvailable()) return false;
        player.sendSystemMessage(Component.literal(review ? "Auction settlement needs administrator review."
                : "Auction settlement in progress. Try again shortly."));
        return true;
    }

    static boolean online(ServerPlayer player) {
        var server = ServerLifecycleHooks.getCurrentServer();
        return server != null && server.getPlayerList().getPlayer(player.getUUID()) == player;
    }

    static void close(Listing listing, ServerPlayer staff, Runnable apply) {
        var economy = Economy.get();
        if (listing.topBidder == null || economy == null
                || !Auctions.currency(listing).map(economy::supportsEscrow).orElse(false)) {
            apply.run();
            return;
        }
        submit(staff, listing, null, staff == null ? "finish" : "remove", apply);
    }

    // Hold the same lock as payments. Persist intent before touching inventory and
    // wait for both saves before acknowledging. Never replay an ambiguous transfer.
    static void inventory(ServerPlayer player, String action, JsonObject row, IntSupplier move, IntConsumer confirmed) {
        if (locked) throw new IllegalStateException("Concurrent auction mutation");
        var server = ServerLifecycleHooks.getCurrentServer();
        var store = Storage.get();
        UUID operation = UUID.randomUUID();
        row.addProperty("operation", operation.toString());
        row.addProperty("time", System.currentTimeMillis());
        row.addProperty("action", action);
        row.addProperty("actor", player.getUUID().toString());
        locked = true;
        JOURNAL.inventory(store, server, row, () -> {
            if (store != Storage.get() || !server.isRunning()) throw new IllegalStateException("Auction stopped");
            return online(player) && player.isAlive() ? move.getAsInt() : 0;
        }, () -> {
            Auctions.saveInventory(player);
            player.containerMenu.broadcastChanges();
        }).whenCompleteAsync((count, error) -> {
            complete(player, operation, error);
            if (error == null) confirmed.accept(count);
        }, server).exceptionally(error -> {
            if (!review) ElementsEconomy.LOGGER.error("Auction notification failed for {}", operation, error);
            return null;
        });
    }

    static CompletableFuture<Void> submit(ServerPlayer player, Listing listing, Money money, String action, Runnable apply) {
        if (locked) throw new IllegalStateException("Concurrent auction mutation");
        locked = true;
        UUID operation = UUID.randomUUID();
        var server = ServerLifecycleHooks.getCurrentServer();
        var store = Storage.get();
        var economy = Economy.get();
        boolean credit = listing == null;
        JsonObject row = new JsonObject();
        row.addProperty("operation", operation.toString());
        row.addProperty("time", System.currentTimeMillis());
        row.addProperty("action", action);
        if (player != null) row.addProperty("actor", player.getUUID().toString());
        if (listing != null) {
            row.addProperty("listing", listing.id);
            row.addProperty("seller", listing.seller.toString());
            row.addProperty("quantity", listing.left);
            row.addProperty("previousBid", listing.topBid);
            if (listing.topBidder != null) row.addProperty("previousBidder", listing.topBidder.toString());
        }
        String currency = credit ? money.currency().id().toString() : listing.currency;
        row.addProperty("currency", currency);
        if (money != null) row.addProperty("amount", money.amount());
        var beneficiary = credit ? player.getUUID() : action.equals("remove") || action.equals("bid")
                ? listing.topBidder : listing.seller;
        var before = balance(beneficiary, currency);
        return store.auctionCheckpoint(() -> JOURNAL.begin(row)).thenComposeAsync(ignored -> {
            if (store != Storage.get() || economy != Economy.get() || !server.isRunning()
                    || (listing != null && Auctions.get(listing.id) != listing))
                throw new IllegalStateException("Auction state changed");
            if (money == null) return CompletableFuture.completedFuture(true);
            var cause = Cause.auction(credit ? "collection" : listing.id, player.getUUID())
                    .withReason(action + " " + operation);
            return economy.escrow(operation, player.getUUID(), money, credit, cause).thenApply(posting -> {
                row.addProperty("txn", posting.transactionId());
                if (posting.result().success()) return true;
                row.addProperty("failure", posting.result().reason().name());
                if (online(player)) player.sendSystemMessage(Component.literal(
                        posting.result().reason() == com.tac5studios.elementsvault.Result.Reason.INSUFFICIENT_FUNDS
                                ? "Insufficient funds for this auction payment." : "Auction payment declined."));
                return false;
            });
        }, server).thenComposeAsync(ok -> {
            if (store != Storage.get() || !server.isRunning()) throw new IllegalStateException("Auction stopped");
            if (ok) apply.run();
            if (beneficiary != null) {
                row.addProperty("boxOwner", beneficiary.toString());
                row.addProperty("boxDelta", balance(beneficiary, currency).subtract(before));
            }
            return store.auctionCheckpoint(() -> JOURNAL.commit(row, "receipts.jsonl"));
        }, server).whenCompleteAsync((ignored, error) -> complete(player, operation, error), server);
    }

    private static void complete(ServerPlayer player, UUID operation, Throwable error) {
        if (error == null) locked = false;
        else {
            review = true;
            ElementsEconomy.LOGGER.error("Auction {} suspended. Reconcile {} before restarting.", operation, PENDING, error);
            if (player != null && online(player)) blocked(player);
        }
    }

    private static java.math.BigInteger balance(UUID id, String currency) {
        return id == null ? java.math.BigInteger.ZERO : CollectionBox.money(id).getOrDefault(currency, java.math.BigInteger.ZERO);
    }
}
