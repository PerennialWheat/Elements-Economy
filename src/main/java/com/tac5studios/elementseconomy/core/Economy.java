package com.tac5studios.elementseconomy.core;

import com.tac5studios.elementseconomy.ElementsEconomy;
import com.tac5studios.elementseconomy.config.EconomyConfig;
import com.tac5studios.elementseconomy.config.Features;
import com.tac5studios.elementseconomy.currency.CurrencyDetector;
import com.tac5studios.elementseconomy.currency.KnownCurrency;
import com.tac5studios.elementseconomy.storage.TransactionLog;
import com.tac5studios.elementsvault.Account;
import com.tac5studios.elementsvault.Capability;
import com.tac5studios.elementsvault.Cause;
import com.tac5studios.elementsvault.Currency;
import com.tac5studios.elementsvault.EconomyAPI;
import com.tac5studios.elementsvault.EconomyService;
import com.tac5studios.elementsvault.Holding;
import com.tac5studios.elementsvault.Money;
import com.tac5studios.elementsvault.Result;
import com.tac5studios.elementsvault.backend.CurrencyBackend;
import com.tac5studios.elementsvault.event.BalanceChangedEvent;
import com.tac5studios.elementsvault.event.RegisterCurrencyBackendsEvent;
import com.tac5studios.elementsvault.event.RegisterShopSaleHandlersEvent;
import com.tac5studios.elementsvault.event.TransactionEvent;
import com.tac5studios.elementsvault.shop.ShopSale;
import com.tac5studios.elementsvault.shop.ShopSaleHandler;
import net.minecraft.network.chat.Component;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerAboutToStartEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.server.ServerLifecycleHooks;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

/**
 * The economy core: every currency backend, the primary currency, and every money change.
 * Commands, shops and the auction house call this directly. Other mods reach it through
 * Elements: Vault ({@link EconomyAPI}), wrapped in {@link ApiFacade} so the api.* switches apply.
 *
 * <p>Starts after storage and currency detection, stops before storage closes.
 */
@EventBusSubscriber(modid = ElementsEconomy.MOD_ID, value = Dist.DEDICATED_SERVER)
public final class Economy implements EconomyService {

    private static Economy instance;

    private final Map<ResourceLocation, CurrencyBackend> backends = new LinkedHashMap<>();
    private final List<ShopSaleHandler> saleHandlers = new ArrayList<>();
    private final DigitalCurrency digitalCurrency = new DigitalCurrency();
    private final DigitalBackend digital = new DigitalBackend(digitalCurrency);
    private Currency primary;
    private ApiFacade facade;

    private Economy() {}

    /** The running economy, or null when the economy is off or the server isn't running. */
    public static Economy get() {
        return instance;
    }

    public static boolean running() {
        return instance != null && instance.primary != null;
    }

    // ---------- server events ----------

    @SubscribeEvent(priority = EventPriority.LOW) // after storage (HIGHEST) and detection (NORMAL)
    public static void onAboutToStart(ServerAboutToStartEvent ignored) {
        if (!Features.on(Features.ECONOMY)) {
            ElementsEconomy.LOGGER.info("[Economy] Economy is turned off in features.toml.");
            return;
        }
        instance = new Economy();
        instance.start();
    }

    @SubscribeEvent
    public static void onStopping(ServerStoppingEvent e) {
        if (instance == null) return;
        if (instance.facade != null) EconomyAPI.clear(instance.facade);
        instance = null;
    }

    @SubscribeEvent
    public static void onLogin(PlayerEvent.PlayerLoggedInEvent e) {
        if (instance == null || !(e.getEntity() instanceof ServerPlayer p)) return;
        Accounts.seen(p);
        instance.startingBalance(p);
    }

    // ---------- setup ----------

    private void start() {
        if (facade != null) {
            EconomyAPI.clear(facade);
            facade = null;
        }
        backends.clear();
        saleHandlers.clear();
        backends.put(digitalCurrency.id(), digital);

        // Coins from detected mods and confirmed vanilla items.
        for (String ns : CurrencyDetector.itemCurrencies()) {
            ItemCurrency c = new ItemCurrency(ns, displayName(ns));
            ItemBackend b = new ItemBackend(c);
            if (b.isAvailable()) backends.put(c.id(), b);
        }

        // Currency mods that keep money in their own data (API, player data, files).
        for (CurrencyBackend b : com.tac5studios.elementseconomy.adapters.Adapters.forDetected()) {
            backends.putIfAbsent(b.currency().id(), b);
        }

        // Other mods' money systems.
        if (Features.on(Features.API, Features.API_EXTERNAL_BACKENDS)) {
            NeoForge.EVENT_BUS.post(new RegisterCurrencyBackendsEvent(b -> {
                if (b.isAvailable() && !backends.containsKey(b.currency().id())) {
                    backends.put(b.currency().id(), b);
                    ElementsEconomy.LOGGER.info("[Economy] Currency added by another mod: {}", b.currency().id());
                }
            }));
            NeoForge.EVENT_BUS.post(new RegisterShopSaleHandlersEvent(h -> {
                if (h.isAvailable()) {
                    saleHandlers.add(h);
                    ElementsEconomy.LOGGER.info("[Economy] Shop sale handler added by another mod: {}", h.id());
                }
            }));
        }

        primary = pickPrimary();
        if (primary == null) {
            ElementsEconomy.LOGGER.warn("[Economy] No currency to use. Turn on currency.digital or install a currency mod.");
            return;
        }
        ElementsEconomy.LOGGER.info("[Economy] Primary currency: {} ({})", primary.name().getString(), primary.id());

        if (Features.on(Features.API)) {
            facade = new ApiFacade(this);
            EconomyAPI.provide(facade);
        }
    }

    /** Rebuild after currency_values.toml or a vanilla confirm changed the coins. */
    public void reload() {
        start();
    }

    private static String displayName(String ns) {
        if ("minecraft".equals(ns)) return "Vanilla items";
        for (KnownCurrency k : CurrencyDetector.found()) {
            if (k.modId().equals(ns)) return k.name();
        }
        return ns;
    }

    private Currency pickPrimary() {
        String wanted = EconomyConfig.PRIMARY.get().trim();
        if (!wanted.isEmpty() && !"auto".equalsIgnoreCase(wanted)) {
            ResourceLocation id = ResourceLocation.tryParse(wanted);
            if (id != null && backends.containsKey(id)) return backends.get(id).currency();
            // A currency item's full ID (e.g. "minecraft:emerald") picks the item currency it belongs to.
            if (id != null && BuiltInRegistries.ITEM.containsKey(id) && CurrencyDetector.isMoney(BuiltInRegistries.ITEM.get(id))) {
                ResourceLocation cid = ResourceLocation.fromNamespaceAndPath(id.getNamespace(), "coins");
                if (backends.containsKey(cid)) return backends.get(cid).currency();
            }
            ElementsEconomy.LOGGER.warn("[Economy] primary_currency '{}' is not installed. Using auto.", wanted);
        }
        // Vanilla items picked with /economy currency setup are the main currency.
        if (com.tac5studios.elementseconomy.currency.CurrencyDetector.VANILLA_ITEMS.equals(
                com.tac5studios.elementseconomy.currency.CurrencyDetector.setupChoice())) {
            ResourceLocation vanilla = ResourceLocation.fromNamespaceAndPath("minecraft", "coins");
            if (backends.containsKey(vanilla)) return backends.get(vanilla).currency();
        }
        Currency detected = firstDetected();
        if (Features.on(Features.CURRENCY_USE_DETECTED) && detected == null) {
            // Found a currency mod, but nothing here can read its balances yet: stay on digital so /bal is never wrong.
            for (KnownCurrency k : CurrencyDetector.found()) {
                if (com.tac5studios.elementseconomy.bridge.Bridges.providing(k.modId())) continue;
                ElementsEconomy.LOGGER.warn("[Economy] {} was found but its balances can't be read. Using digital money instead.", k.name());
            }
        }
        if (Features.on(Features.CURRENCY_USE_DETECTED) && detected != null) return detected;
        if (Features.on(Features.CURRENCY_DIGITAL)) return digitalCurrency;
        return detected;
    }

    /**
     * First non-digital currency, in the order the detector found the mods.
     * Mods that keep money in their own data are only used when their adapter connected.
     */
    private Currency firstDetected() {
        for (KnownCurrency k : CurrencyDetector.found()) {
            // Mods that Elements: Economy is the money provider for hold our own money, not theirs.
            if (com.tac5studios.elementseconomy.bridge.Bridges.providing(k.modId())) continue;
            boolean coinMod = k.kind() == com.tac5studios.elementseconomy.currency.CurrencyKind.ITEMS;
            for (CurrencyBackend b : backends.values()) {
                if (b == digital || !b.currency().sourceMod().equals(k.modId())) continue;
                boolean external = b.currency().kind() == com.tac5studios.elementsvault.CurrencyKind.EXTERNAL;
                // A mod with its own balance only counts through that balance: its coins alone would show a wrong total.
                if (coinMod || external) return b.currency();
            }
        }
        // Currencies added by other mods through Elements: Vault. Confirmed vanilla items are never picked here:
        // they only become the main currency when primary_currency names one of them.
        java.util.Set<String> known = new java.util.HashSet<>();
        for (KnownCurrency k : CurrencyDetector.found()) known.add(k.modId());
        for (CurrencyBackend b : backends.values()) {
            if (b == digital || b.currency() instanceof ItemCurrency) continue;
            if (!known.contains(b.currency().sourceMod())) return b.currency();
        }
        return null;
    }

    private void startingBalance(ServerPlayer p) {
        if (!Features.on(Features.ECONOMY, Features.ECO_STARTING_BALANCE)) return;
        if (!activeCurrencies().contains(digitalCurrency) || digital.hasAccount(p.getUUID())) return;
        BigInteger start = Amounts.parseOrZero(EconomyConfig.STARTING_BALANCE.get(), digitalCurrency.decimals()).orElse(BigInteger.ZERO);
        digital.set(p.getUUID(), start, Cause.system("starting balance"));
        if (start.signum() > 0) TransactionLog.add("START", p.getGameProfile().getName() + " " + digitalCurrency.format(start).getString());
    }

    // ---------- currencies ----------

    @Override
    public String providerName() {
        return "Elements: Economy";
    }

    @Override
    public Currency primaryCurrency() {
        return primary;
    }

    @Override
    public List<Currency> activeCurrencies() {
        if (primary == null) return List.of();
        if (!Features.on(Features.CURRENCY_MULTIPLE)) return List.of(primary);
        List<Currency> out = new ArrayList<>();
        out.add(primary);
        for (CurrencyBackend b : backends.values()) {
            if (!b.currency().equals(primary)) out.add(b.currency());
        }
        return out;
    }

    @Override
    public Collection<Currency> currencies() {
        return backends.values().stream().map(CurrencyBackend::currency).toList();
    }

    @Override
    public Optional<Currency> currency(ResourceLocation id) {
        CurrencyBackend b = backends.get(id);
        return b == null ? Optional.empty() : Optional.of(b.currency());
    }

    /** The registered handler that settles this sale, or null for the built-in money flow. */
    public ShopSaleHandler saleHandlerFor(ShopSale sale) {
        for (ShopSaleHandler h : saleHandlers) {
            if (h.handles(sale)) return h;
        }
        return null;
    }

    /** True when another mod registered a shop sale handler (for example a ledger-backed economy). */
    public boolean hasSaleHandler() {
        return !saleHandlers.isEmpty();
    }

    public DigitalCurrency digitalCurrency() {
        return digitalCurrency;
    }

    /** The coins the bank (digital money) is counted in: the primary currency when it's coins, otherwise the first coin mod found. Null without a coin mod. */
    public ItemCurrency bankCoins() {
        if (primary instanceof ItemCurrency ic) return ic;
        for (CurrencyBackend b : backends.values()) {
            if (b.currency() instanceof ItemCurrency ic) return ic;
        }
        return null;
    }

    /** What one smallest currency item is worth in whole digital money. Always 1:1. */
    public BigDecimal coinRate(ItemCurrency coin) {
        return parity(coin);
    }

    /** A digital amount as the bank coins' value, when it converts to a whole number. */
    public Optional<Long> digitalAsCoins(BigInteger digitalAmount) {
        ItemCurrency coin = bankCoins();
        if (coin == null) return Optional.empty();
        BigDecimal v = new BigDecimal(digitalAmount).movePointLeft(digitalCurrency.decimals()).divide(coinRate(coin), 10, RoundingMode.HALF_UP).stripTrailingZeros();
        if (v.scale() > 0) return Optional.empty();
        try {
            return Optional.of(v.longValueExact());
        } catch (ArithmeticException ex) {
            return Optional.empty();
        }
    }

    private CurrencyBackend backend(Currency c) {
        return backends.get(c.id());
    }

    /** Typed text -> money in that currency. Empty when it isn't a valid amount. */
    public Optional<Money> parse(Currency c, String text) {
        return c.parse(text).map(c::of);
    }

    public String format(Money m) {
        return m.currency().format(m.amount()).getString();
    }

    // ---------- reading ----------

    @Override
    public Money balance(UUID player, Currency currency) {
        CurrencyBackend b = backend(currency);
        if (b == null) return currency.zero();
        try {
            return currency.of(b.balance(player));
        } catch (RuntimeException ex) {
            ElementsEconomy.LOGGER.warn("[Economy] Could not read {} balance: {}", currency.id(), ex.toString());
            return currency.zero();
        }
    }

    @Override
    public List<Holding> top(Currency currency, int limit) {
        CurrencyBackend b = backend(currency);
        if (b == null || !currency.can(Capability.LIST_ALL)) return List.of();
        return b.top(limit);
    }

    // ---------- dry runs ----------

    @Override
    public Result canWithdraw(UUID player, Money money) {
        Result bad = check(player, money);
        if (bad != null) return bad;
        if (!backend(money.currency()).canWithdraw(player, money.amount())) {
            return Result.fail(Result.Reason.INSUFFICIENT_FUNDS, money, Component.literal("Not enough money"));
        }
        return Result.allowed(money);
    }

    @Override
    public Result canDeposit(UUID player, Money money) {
        Result bad = check(player, money);
        if (bad != null) return bad;
        if (!backend(money.currency()).canDeposit(player, money.amount())) {
            return Result.fail(Result.Reason.NOT_SUPPORTED, money, Component.literal("Can't receive this right now"));
        }
        return Result.allowed(money);
    }

    /** Shared checks. Null when everything is fine. */
    private Result check(UUID player, Money money) {
        if (money.isNegative()) return Result.fail(Result.Reason.INVALID_AMOUNT, money);
        CurrencyBackend b = backend(money.currency());
        if (b == null) return Result.fail(Result.Reason.NOT_SUPPORTED, money, Component.literal("Unknown currency"));
        if (!isOnline(player) && !money.currency().can(Capability.OFFLINE_WRITE) && !money.currency().can(Capability.ITEM_BACKED)) {
            return Result.fail(Result.Reason.OFFLINE_NOT_SUPPORTED, money, Component.literal("Player must be online"));
        }
        return null;
    }

    public static boolean isOnline(UUID player) {
        MinecraftServer s = ServerLifecycleHooks.getCurrentServer();
        return s != null && s.getPlayerList().getPlayer(player) != null;
    }

    // ---------- paying with the bank ----------

    /** Paying from the bank applies: the price is in currency items and the feature is on. */
    private boolean bankPays(Currency c) {
        return c instanceof ItemCurrency && Features.on(Features.CURRENCY_PAY_FROM_BANK);
    }

    /** Whole smallest currency items a digital amount covers (rounded down). */
    private BigInteger bankAsItems(ItemCurrency coin, BigInteger digitalAmount) {
        return new BigDecimal(digitalAmount).movePointLeft(digitalCurrency.decimals())
                .divide(coinRate(coin), 0, RoundingMode.FLOOR).toBigInteger().max(BigInteger.ZERO);
    }

    /** Digital money that pays for an amount of smallest currency items (rounded up). */
    private BigInteger itemsAsBank(ItemCurrency coin, BigInteger items) {
        return new BigDecimal(items).multiply(coinRate(coin)).movePointRight(digitalCurrency.decimals())
                .setScale(0, RoundingMode.CEILING).toBigInteger();
    }

    /** Item currencies may need both inventory and bank, so keep their existing calculation. */
    public java.util.Optional<java.util.concurrent.CompletionStage<BigInteger>> previewBalance(UUID player, Currency currency) {
        CurrencyBackend b = backend(currency);
        return b == null || bankPays(currency) ? java.util.Optional.empty() : b.previewBalance(player);
    }

    /**
     * What a player can spend on items in this currency: the currency items they carry, plus their bank when
     * paying from the bank is on. Same as {@link #balance} otherwise.
     */
    public Money spendable(UUID player, Currency currency) {
        Money carried = balance(player, currency);
        if (!bankPays(currency)) return carried;
        ItemCurrency coin = (ItemCurrency) currency;
        BigInteger bank = bankAsItems(coin, balance(player, digitalCurrency).amount());
        return currency.of(carried.amount().add(bank));
    }

    /**
     * Pays for items (shops, server shops, auction house, shop fees). With currency items and paying from the bank
     * on, the carried items and the bank both count, in the order set by bank.pay_order in economy.toml. Otherwise
     * the same as {@link #withdraw}. Either everything is paid or nothing is.
     */
    public Result pay(UUID player, Money price, Cause cause) {
        if (!bankPays(price.currency())) return withdraw(player, price, cause);
        ItemCurrency coin = (ItemCurrency) price.currency();
        BigInteger cost = price.amount();
        BigInteger carried = balance(player, coin).amount();
        BigInteger bank = bankAsItems(coin, balance(player, digitalCurrency).amount());
        if (carried.add(bank).compareTo(cost) < 0) {
            return Result.fail(Result.Reason.INSUFFICIENT_FUNDS, price, Component.literal("Not enough money"));
        }
        BigInteger fromBank = "bank_first".equals(EconomyConfig.PAY_ORDER.get())
                ? cost.min(bank)
                : cost.subtract(carried).max(BigInteger.ZERO);
        BigInteger fromItems = cost.subtract(fromBank);
        if (fromBank.signum() == 0) return withdraw(player, price, cause);

        Result items = null;
        if (fromItems.signum() > 0) {
            items = withdraw(player, coin.of(fromItems), cause);
            if (!items.success()) return items;
        }
        Result banked = withdraw(player, digitalCurrency.of(itemsAsBank(coin, fromBank)), cause.withReason(cause.reason().isEmpty() ? "from bank" : cause.reason() + ", from bank"));
        if (!banked.success()) {
            if (items != null) deposit(player, coin.of(fromItems), Cause.system("refund: bank payment failed"));
            return banked;
        }
        return Result.ok(price, coin.of(carried), coin.of(carried.subtract(fromItems)));
    }

    // ---------- changes ----------

    @Override
    public Result withdraw(UUID player, Money money, Cause cause) {
        return change(TransactionEvent.Type.WITHDRAW, player, null, money, cause,
                m -> backend(m.currency()).withdraw(player, m.amount(), cause));
    }

    /**
     * The part of an amount that can actually be paid out. For coin currencies, value smaller than the
     * smallest coin can't be handed over, so it stays where it is (till, collection box) instead of vanishing.
     */
    public static BigInteger payable(Currency currency, BigInteger amount) {
        return currency instanceof ItemCurrency ic ? ic.payable(amount) : amount.max(BigInteger.ZERO);
    }

    /**
     * An amount from a config file. Unlike typed prices, values that aren't whole coins are rounded up
     * instead of being ignored (so a fee of 10 with a smallest coin of 50 becomes 50, not free).
     */
    public static java.util.Optional<BigInteger> configAmount(Currency currency, String text) {
        return Amounts.parse(text, currency.decimals()).map(v -> roundUp(currency, v));
    }

    /** For coin currencies, the next amount that whole coins can pay (prices, bids). Others unchanged. */
    public static BigInteger roundUp(Currency currency, BigInteger amount) {
        return currency instanceof ItemCurrency ic && amount.signum() > 0 ? ic.roundUp(amount) : amount;
    }

    @Override
    public Result deposit(UUID player, Money money, Cause cause) {
        return change(TransactionEvent.Type.DEPOSIT, player, null, money, cause,
                m -> backend(m.currency()).deposit(player, m.amount(), cause));
    }

    @Override
    public Result set(UUID player, Money money, Cause cause) {
        return change(TransactionEvent.Type.SET, player, null, money, cause,
                m -> backend(m.currency()).set(player, m.amount(), cause));
    }

    @Override
    public Result transfer(UUID from, UUID to, Money money, Cause cause) {
        if (from.equals(to)) return Result.fail(Result.Reason.NOT_SUPPORTED, money, Component.literal("Same player"));
        Result bad = check(to, money);
        if (bad != null) return bad;
        return change(TransactionEvent.Type.TRANSFER, from, to, money, cause, m -> {
            CurrencyBackend b = backend(m.currency());
            if (!b.canDeposit(to, m.amount())) {
                return Result.fail(Result.Reason.OFFLINE_NOT_SUPPORTED, m, Component.literal("Player must be online"));
            }
            var atomic = b.transferAtomic(from, to, m.amount(), cause);
            if (atomic.isPresent()) return atomic.get();
            Result out = b.withdraw(from, m.amount(), cause);
            if (!out.success()) return out;
            Result in = b.deposit(to, m.amount(), cause);
            if (!in.success()) {
                b.deposit(from, m.amount(), Cause.system("refund: " + in.reason())); // put it back
                return in;
            }
            return out;
        });
    }

    public boolean deferredPayment(Currency currency) {
        var provider = backend(currency);
        return provider instanceof CurrencyBackend.AsyncBalances && provider instanceof CurrencyBackend.AsyncTransfers;
    }

    /** Keep the original server-thread contract for providers without an asynchronous read. */
    public java.util.concurrent.CompletableFuture<Money> submitBalance(UUID player, Currency currency) {
        if (backend(currency) instanceof CurrencyBackend.AsyncBalances provider) {
            var server = ServerLifecycleHooks.getCurrentServer();
            return provider.balanceAsync(player).thenApplyAsync(currency::of, server).toCompletableFuture();
        }
        return java.util.concurrent.CompletableFuture.completedFuture(balance(player, currency));
    }

    public java.util.concurrent.CompletableFuture<Result> submitTransfer(UUID from, UUID to, Money money, Cause cause) {
        var backend = backend(money.currency());
        if (!(backend instanceof CurrencyBackend.AsyncTransfers provider)) {
            return java.util.concurrent.CompletableFuture.completedFuture(transfer(from, to, money, cause));
        }
        var server = ServerLifecycleHooks.getCurrentServer();
        var result = new java.util.concurrent.CompletableFuture<Result>();
        Result bad = from.equals(to) ? Result.fail(Result.Reason.NOT_SUPPORTED, money, Component.literal("Same player"))
                : check(to, money);
        if (bad == null) bad = check(from, money);
        if (bad != null || money.isZero()) {
            result.complete(bad != null ? bad : Result.fail(Result.Reason.INVALID_AMOUNT, money));
            return result;
        }
        boolean events = Features.on(Features.API, Features.API_EVENTS);
        var type = TransactionEvent.Type.TRANSFER;
        Money adjusted = money;
        if (events) {
            var pre = NeoForge.EVENT_BUS.post(new TransactionEvent.Pre(type, from, to, money, cause));
            if (pre.isCanceled()) {
                result.complete(Result.fail(Result.Reason.CANCELLED, money, Component.literal("Cancelled")));
                return result;
            }
            adjusted = pre.amount();
        }
        Money amount = adjusted;
        if (amount.isNegative() || amount.isZero()) {
            result.complete(Result.fail(Result.Reason.INVALID_AMOUNT, amount));
        } else if (!backend.canDeposit(to, amount.amount())) {
            result.complete(Result.fail(Result.Reason.OFFLINE_NOT_SUPPORTED, amount));
        } else {
            return provider.transferAsync(from, to, amount.amount(), cause).thenApplyAsync(receipt -> {
                Result paid = receipt.result();
                try {
                    if (paid.success()) {
                        log(type, from, to, amount, cause);
                        history(type, from, to, amount, cause);
                        if (events) {
                            NeoForge.EVENT_BUS.post(new TransactionEvent.Post(type, from, to, amount, cause, paid));
                            NeoForge.EVENT_BUS.post(new BalanceChangedEvent(from, paid.before(), paid.after()));
                            var after = receipt.recipientAfter();
                            NeoForge.EVENT_BUS.post(new BalanceChangedEvent(to, after.subtract(amount), after));
                        }
                    }
                } catch (RuntimeException ex) {
                    ElementsEconomy.LOGGER.error("[Economy] Transfer committed but notification failed.", ex);
                }
                return paid;
            }, server).toCompletableFuture();
        }
        return result;
    }

    /** Runs one change with checks, events, log and history around it. */
    public boolean supportsEscrow(Currency currency) {
        return !bankPays(currency) && backend(currency) instanceof CurrencyBackend.AsyncEscrow;
    }

    /** Fixed-price escrow cannot accept an event changing the listing's consideration. */
    public java.util.concurrent.CompletionStage<CurrencyBackend.AsyncEscrow.Posting> escrow(
            UUID operation, UUID player, Money money, boolean credit, Cause cause) {
        var provider = (CurrencyBackend.AsyncEscrow) backend(money.currency());
        var type = credit ? TransactionEvent.Type.DEPOSIT : TransactionEvent.Type.WITHDRAW;
        boolean events = Features.on(Features.API, Features.API_EVENTS);
        Result bad = check(player, money);
        if (bad == null && events) {
            var pre = NeoForge.EVENT_BUS.post(new TransactionEvent.Pre(type, player, null, money, cause));
            if (pre.isCanceled() || !money.equals(pre.amount())) bad = Result.fail(Result.Reason.CANCELLED, money);
        }
        if (bad != null) return java.util.concurrent.CompletableFuture.completedFuture(
                new CurrencyBackend.AsyncEscrow.Posting(bad, 0));
        return provider.escrow(operation, player, money.amount(), credit, cause).thenApplyAsync(posting -> {
            Result paid = posting.result();
            if (paid.success()) {
                try {
                    log(type, player, null, money, cause);
                    history(type, player, null, money, cause);
                    if (events) {
                        NeoForge.EVENT_BUS.post(new TransactionEvent.Post(type, player, null, money, cause, paid));
                        NeoForge.EVENT_BUS.post(new BalanceChangedEvent(player, paid.before(), paid.after()));
                    }
                } catch (RuntimeException ex) {
                    ElementsEconomy.LOGGER.error("Notification failed for auction transaction {}", posting.transactionId(), ex);
                }
            }
            return posting;
        }, ServerLifecycleHooks.getCurrentServer());
    }

    private Result change(TransactionEvent.Type type, UUID player, UUID other, Money money, Cause cause, Function<Money, Result> op) {
        if (money.isNegative() || (type != TransactionEvent.Type.SET && money.isZero())) {
            return Result.fail(Result.Reason.INVALID_AMOUNT, money);
        }
        Result bad = check(player, money);
        if (bad != null) return bad;

        boolean events = Features.on(Features.API, Features.API_EVENTS);
        Money before = balance(player, money.currency());
        if (events) {
            TransactionEvent.Pre pre = NeoForge.EVENT_BUS.post(new TransactionEvent.Pre(type, player, other, money, cause));
            if (pre.isCanceled()) return Result.fail(Result.Reason.CANCELLED, money, Component.literal("Cancelled"));
            money = pre.amount();
        }

        Result r;
        try {
            r = op.apply(money);
        } catch (RuntimeException ex) {
            ElementsEconomy.LOGGER.error("[Economy] {} of {} failed.", type, money, ex);
            r = Result.fail(Result.Reason.BACKEND_ERROR, money, Component.literal("Something went wrong"));
        }
        if (!r.success()) return r;

        log(type, player, other, money, cause);
        history(type, player, other, money, cause);
        if (events) {
            NeoForge.EVENT_BUS.post(new TransactionEvent.Post(type, player, other, money, cause, r));
            NeoForge.EVENT_BUS.post(new BalanceChangedEvent(player, before, balance(player, money.currency())));
            if (other != null) {
                Money otherAfter = balance(other, money.currency());
                NeoForge.EVENT_BUS.post(new BalanceChangedEvent(other, otherAfter.subtract(money), otherAfter));
            }
        }
        return r;
    }

    private void log(TransactionEvent.Type type, UUID player, UUID other, Money money, Cause cause) {
        StringBuilder line = new StringBuilder(Accounts.name(player));
        if (other != null) line.append(" -> ").append(Accounts.name(other));
        line.append(' ').append(format(money)).append(" (").append(money.currency().name().getString()).append(')');
        line.append(" [").append(cause.type().name().toLowerCase());
        if (!cause.source().isEmpty()) line.append(' ').append(cause.source());
        if (cause.actor() != null && !cause.actor().equals(player)) line.append(" by ").append(Accounts.name(cause.actor()));
        line.append(']');
        if (!cause.reason().isEmpty()) line.append(" \"").append(cause.reason()).append('"');
        TransactionLog.add(type == TransactionEvent.Type.TRANSFER ? "PAY" : type.name(), line.toString());
    }

    private void history(TransactionEvent.Type type, UUID player, UUID other, Money money, Cause cause) {
        String kind = cause.type().name().toLowerCase();
        switch (type) {
            case TRANSFER -> {
                Accounts.record(player, kind, other, money, cause.reason(), false);
                Accounts.record(other, kind, player, money, cause.reason(), true);
            }
            case DEPOSIT -> Accounts.record(player, kind, cause.actor(), money, cause.reason(), true);
            case WITHDRAW -> Accounts.record(player, kind, cause.actor(), money, cause.reason(), false);
            case SET -> Accounts.record(player, kind + " set", cause.actor(), money, cause.reason(), true);
        }
    }

    // ---------- named accounts (team banks) ----------

    /** True when the backend keeps named accounts itself. */
    private boolean backendAccounts(Currency currency) {
        CurrencyBackend b = backend(currency);
        return b != null && b.supportsAccounts();
    }

    @Override
    public boolean supportsAccounts(Currency currency) {
        return Features.on(Features.API, Features.API_NAMED_ACCOUNTS) && backend(currency) != null;
    }

    private static boolean badName(Account a) {
        return a.name() == null || a.name().isBlank() || a.name().contains("|");
    }

    @Override
    public boolean hasAccount(Account account) {
        if (account.isDefault()) return true;
        if (!supportsAccounts(account.currency())) return false;
        if (backendAccounts(account.currency())) return backend(account.currency()).hasAccount(account);
        return NamedAccounts.exists(account);
    }

    @Override
    public Result createAccount(Account account, Cause cause) {
        Money zero = account.currency().zero();
        if (account.isDefault()) return Result.ok(zero, null, null);
        if (!supportsAccounts(account.currency())) return Result.fail(Result.Reason.NOT_SUPPORTED, zero);
        if (backendAccounts(account.currency())) {
            Result r = backend(account.currency()).createAccount(account, cause);
            if (r.success()) accountLog("OPEN", account, zero, cause);
            return r;
        }
        if (badName(account)) return Result.fail(Result.Reason.NOT_SUPPORTED, zero, Component.literal("Bad account name"));
        if (NamedAccounts.exists(account)) return Result.fail(Result.Reason.NOT_SUPPORTED, zero, Component.literal("Account already exists"));
        NamedAccounts.create(account);
        accountLog("OPEN", account, zero, cause);
        return Result.ok(zero, zero, zero);
    }

    @Override
    public Result deleteAccount(Account account, Cause cause) {
        Money zero = account.currency().zero();
        if (account.isDefault() || !supportsAccounts(account.currency())) return Result.fail(Result.Reason.NOT_SUPPORTED, zero);
        if (backendAccounts(account.currency())) {
            Result r = backend(account.currency()).deleteAccount(account, cause);
            if (r.success()) accountLog("CLOSE", account, zero, cause);
            return r;
        }
        if (!NamedAccounts.exists(account)) return Result.fail(Result.Reason.ACCOUNT_MISSING, zero);
        if (NamedAccounts.amount(account).signum() != 0) {
            return Result.fail(Result.Reason.LIMIT, balance(account), Component.literal("Account isn't empty"));
        }
        NamedAccounts.delete(account);
        accountLog("CLOSE", account, zero, cause);
        return Result.ok(zero, zero, zero);
    }

    @Override
    public List<Account> accounts(UUID owner, Currency currency) {
        List<Account> out = new ArrayList<>();
        out.add(Account.of(owner, currency));
        if (supportsAccounts(currency)) {
            if (backendAccounts(currency)) out.addAll(backend(currency).accounts(owner));
            else out.addAll(NamedAccounts.of(owner, currency));
        }
        return out;
    }

    @Override
    public Money balance(Account account) {
        if (account.isDefault()) return balance(account.owner(), account.currency());
        if (!supportsAccounts(account.currency())) return account.currency().zero();
        if (backendAccounts(account.currency())) return account.currency().of(backend(account.currency()).balance(account));
        return account.currency().of(NamedAccounts.amount(account));
    }

    @Override
    public Result canWithdraw(Account account, Money money) {
        if (account.isDefault()) return canWithdraw(account.owner(), money);
        if (money.isNegative()) return Result.fail(Result.Reason.INVALID_AMOUNT, money);
        if (!money.currency().id().equals(account.currency().id())) {
            return Result.fail(Result.Reason.NOT_SUPPORTED, money, Component.literal("Wrong currency for this account"));
        }
        if (!supportsAccounts(account.currency())) return Result.fail(Result.Reason.NOT_SUPPORTED, money);
        if (backendAccounts(account.currency())) {
            CurrencyBackend b = backend(account.currency());
            if (!b.hasAccount(account)) return Result.fail(Result.Reason.ACCOUNT_MISSING, money);
            return b.canWithdraw(account, money.amount()) ? Result.allowed(money)
                    : Result.fail(Result.Reason.INSUFFICIENT_FUNDS, money, Component.literal("Not enough money"));
        }
        if (!NamedAccounts.exists(account)) return Result.fail(Result.Reason.ACCOUNT_MISSING, money);
        return NamedAccounts.amount(account).compareTo(money.amount()) >= 0 ? Result.allowed(money)
                : Result.fail(Result.Reason.INSUFFICIENT_FUNDS, money, Component.literal("Not enough money"));
    }

    @Override
    public Result canDeposit(Account account, Money money) {
        if (account.isDefault()) return canDeposit(account.owner(), money);
        if (money.isNegative()) return Result.fail(Result.Reason.INVALID_AMOUNT, money);
        if (!money.currency().id().equals(account.currency().id())) {
            return Result.fail(Result.Reason.NOT_SUPPORTED, money, Component.literal("Wrong currency for this account"));
        }
        if (!supportsAccounts(account.currency())) return Result.fail(Result.Reason.NOT_SUPPORTED, money);
        if (backendAccounts(account.currency())) {
            CurrencyBackend b = backend(account.currency());
            if (!b.hasAccount(account)) return Result.fail(Result.Reason.ACCOUNT_MISSING, money);
            return b.canDeposit(account, money.amount()) ? Result.allowed(money)
                    : Result.fail(Result.Reason.NOT_SUPPORTED, money, Component.literal("Can't receive this right now"));
        }
        return NamedAccounts.exists(account) ? Result.allowed(money) : Result.fail(Result.Reason.ACCOUNT_MISSING, money);
    }

    /** Checks for a change on a named account. Null when it can go ahead. */
    private Result accountCheck(Account account, Money money) {
        if (money.isNegative() || money.isZero()) return Result.fail(Result.Reason.INVALID_AMOUNT, money);
        if (!money.currency().id().equals(account.currency().id())) {
            return Result.fail(Result.Reason.NOT_SUPPORTED, money, Component.literal("Wrong currency for this account"));
        }
        if (!supportsAccounts(account.currency())) return Result.fail(Result.Reason.NOT_SUPPORTED, money);
        if (!hasAccount(account)) return Result.fail(Result.Reason.ACCOUNT_MISSING, money);
        return null;
    }

    @Override
    public Result withdraw(Account account, Money money, Cause cause) {
        if (account.isDefault()) return withdraw(account.owner(), money, cause);
        Result bad = accountCheck(account, money);
        if (bad != null) return bad;
        if (backendAccounts(account.currency())) {
            Result r = backend(account.currency()).withdraw(account, money.amount(), cause);
            if (r.success()) accountLog("WITHDRAW", account, money, cause);
            return r;
        }
        BigInteger now = NamedAccounts.amount(account);
        if (now.compareTo(money.amount()) < 0) {
            return Result.fail(Result.Reason.INSUFFICIENT_FUNDS, money, Component.literal("Not enough money"));
        }
        BigInteger after = now.subtract(money.amount());
        NamedAccounts.setAmount(account, after);
        accountLog("WITHDRAW", account, money, cause);
        return Result.ok(money, money.currency().of(now), money.currency().of(after));
    }

    @Override
    public Result deposit(Account account, Money money, Cause cause) {
        if (account.isDefault()) return deposit(account.owner(), money, cause);
        Result bad = accountCheck(account, money);
        if (bad != null) return bad;
        if (backendAccounts(account.currency())) {
            Result r = backend(account.currency()).deposit(account, money.amount(), cause);
            if (r.success()) accountLog("DEPOSIT", account, money, cause);
            return r;
        }
        BigInteger now = NamedAccounts.amount(account);
        BigInteger after = now.add(money.amount());
        NamedAccounts.setAmount(account, after);
        accountLog("DEPOSIT", account, money, cause);
        return Result.ok(money, money.currency().of(now), money.currency().of(after));
    }

    @Override
    public Result transfer(Account from, Account to, Money money, Cause cause) {
        if (from.isDefault() && to.isDefault()) return transfer(from.owner(), to.owner(), money, cause);
        if (from.equals(to)) return Result.fail(Result.Reason.NOT_SUPPORTED, money, Component.literal("Same account"));
        if (!from.currency().id().equals(to.currency().id())) {
            return Result.fail(Result.Reason.NOT_SUPPORTED, money, Component.literal("Different currencies"));
        }
        Result room = canDeposit(to, money);
        if (!room.success()) return room;
        Result out = withdraw(from, money, cause);
        if (!out.success()) return out;
        Result in = deposit(to, money, cause);
        if (!in.success()) deposit(from, money, Cause.system("refund: " + in.reason()));
        return in.success() ? out : in;
    }

    private void accountLog(String kind, Account account, Money money, Cause cause) {
        StringBuilder line = new StringBuilder("account ").append(account.name()).append(" of ").append(account.owner());
        line.append(' ').append(format(money)).append(" (").append(money.currency().name().getString()).append(')');
        line.append(" [").append(cause.type().name().toLowerCase());
        if (!cause.source().isEmpty()) line.append(' ').append(cause.source());
        if (cause.actor() != null) line.append(" by ").append(Accounts.name(cause.actor()));
        line.append(']');
        if (!cause.reason().isEmpty()) line.append(" \"").append(cause.reason()).append('"');
        TransactionLog.add("ACCOUNT_" + kind, line.toString());
    }

    // ---------- converting ----------

    /**
     * What one smallest unit of a currency is worth in whole digital money. Money is 1:1 everywhere: one whole unit of
     * any currency (1 Emerald, 1 dollar, 1 coin) is worth one whole unit of any other. Never empty.
     */
    public Optional<BigDecimal> rate(Currency c) {
        return Optional.of(parity(c));
    }

    /** One whole unit = one whole digital money; a currency with decimals counts per smallest unit (0.01 for 2). */
    public static BigDecimal parity(Currency c) {
        return BigDecimal.ONE.movePointLeft(Math.max(0, c.decimals()));
    }

    /** True for currencies players hold as items (a money mod's items or confirmed vanilla items). */
    public static boolean isPhysical(Currency c) {
        return c instanceof ItemCurrency;
    }

    /**
     * Worth of one smallest unit of {@code to} when converting from {@code from}. The one case that can use a rates line
     * is moving from digital money (built-in or another mod's balance) to a physical currency; everything else is 1:1.
     */
    public BigDecimal targetRate(Currency from, Currency to) {
        if (!isPhysical(from) && isPhysical(to)) return rateFor(to.id().toString()).orElse(parity(to));
        return parity(to);
    }

    /** The rates line for a currency id, or empty. Only used by {@link #targetRate}. */
    public static Optional<BigDecimal> rateFor(String id) {
        for (String line : EconomyConfig.RATES.get()) {
            int eq = line.indexOf('=');
            if (eq <= 0 || !line.substring(0, eq).trim().equals(id)) continue;
            try {
                BigDecimal r = new BigDecimal(line.substring(eq + 1).trim());
                return r.signum() > 0 ? Optional.of(r) : Optional.empty();
            } catch (NumberFormatException ignored) {
                return Optional.empty(); // bad line
            }
        }
        return Optional.empty();
    }

    @Override
    public Optional<Money> convert(Money money, Currency target) {
        if (money.currency().equals(target)) return Optional.of(money);
        Optional<BigDecimal> from = rate(money.currency());
        Optional<BigDecimal> to = rate(target);
        if (from.isEmpty() || to.isEmpty()) return Optional.empty();
        BigDecimal worth = new BigDecimal(money.amount()).multiply(from.get());
        BigInteger out = worth.divide(to.get(), 0, RoundingMode.DOWN).toBigInteger();
        return Optional.of(target.of(out));
    }

    @Override
    public List<ItemStack> toItems(Money money) {
        if (money.currency() instanceof ItemCurrency ic) return Coins.stacks(ic.namespace(), Amounts.toLong(money.amount()));
        return List.of();
    }

    @Override
    public Money fromItems(Collection<ItemStack> stacks, Currency currency) {
        if (currency instanceof ItemCurrency ic) return currency.of(Coins.valueOf(stacks, ic.namespace()));
        return currency.zero();
    }

    @Override
    public boolean isCurrencyItem(ItemStack stack) {
        return !stack.isEmpty() && Coins.currencyOf(stack.getItem()) != null;
    }
}
