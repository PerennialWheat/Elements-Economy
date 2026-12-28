# Run Elements with Hibernia

Use the `hibernia` branches of Elements Economy and Elements Vault as siblings
of the `neoforge` economy checkout. Check out the two revisions pinned in the
[workflow](https://github.com/PerennialWheat/hibernia-economy/blob/neoforge/.github/workflows/neoforge.yml) for your economy commit.
Use Java 21 and run `sh gradlew :jarJar :check` here or
`.\gradlew.bat :jarJar :check` on Windows. The build uses local Vault sources.
Use the 1.21.1 runtime jars from the two `build/libs` directories. Follow the
[six-mod installation guide](https://github.com/PerennialWheat/hibernia-economy/blob/neoforge/NEOFORGE-DEPLOY.md) for the rest.

## Verify the provider

Check the startup log and `/economy version` before accepting players. Confirm
`treasury:credits` is the active currency and the Treasury shop sale handler is
registered. Keep external backends and the event API available in
`config/elements_economy/features.toml`. On an existing server, stop if an
unexpected currency appears. Do not run a currency switch, import old ChestShop
data or create a second starting balance to fix a missing provider.

## Commands

| Task | In game |
|---|---|
| Check or send money | `/bal`, `/balance`, `/pay Steve 5 lunch`, `/transactions` and `/baltop` use Treasury. |
| Adjust funds | Treasury handles `/eco`. Check the preview before confirming a set or reset. |
| Find offers | `/find diamond` searches registered offers. A container may have several rows. |
| Create a shop | Look at a supported container and use `/shop create buy`, `/shop create sell` or `/shop create both`. Use `/shop manage` to set prices and quantities. |
| Manage overflow | Look at the Create vault controller for `/shop vault link`, then at each shop for `/shop vault add`. Use `/shop vault remove` at the shop to unlink. |
| Manage an admin container | `/shop admin true` enables unlimited stock and room. `/shop admin false` restores ordinary operation. Check funding separately. |
| Run a server shop | `/economy shop list`, `/economy shop edit <name>` and `/shop open <name>`. Use `/shop server-account <shop> <account>` or `clear` in place of the account. |
| Auction items | Hold the stack and use `/ah sell`. Buy-now prices are per item. Bids cover the entire lot. Use `/ah listings` and `/ah collect` for proceeds, refunds and items. |
| Reload Elements | `/economy reload` re-reads supported settings and stored data. Restart for command registration changes. Keep storage unchanged during pending payments. |

Treasury wins even with the overlap guard disabled or `treasury_commands` forced on.
The optional `/payments` history only covers events recorded by Elements.
Use Treasury transaction IDs to investigate money. Named aliases and synthetic
shop owner UUIDs are not player wallets. Use [account ownership instructions](https://github.com/PerennialWheat/hibernia-economy/blob/neoforge/economy-explorer/docs/guides/chestshop-business.md)
before changing a shop owner.

## Settlement and recovery

For Treasury-backed trades, follow the account payment shown in the owner menu.
Staff can assign server-shop funding separately. Unlimited stock does not give
a linked account unlimited money. Stock changes are normally observed through
events. Direct edits can lag until the recovery sweep (five minutes by default)
or the next chunk load.

The auction house serializes financial changes. Wait for confirmation.
The server checks the deadline when you confirm a purchase or bid. A transaction
accepted before the deadline can finish afterward. Expired lots wait for the
current payment to finish before settlement. A restart rebuilds the queue from
stored listings, subject to the same pending journal checks.
Listing and taking items wait for the player save and auction store. Keep
holding the listed stack until confirmation. Take-all skips stacks that do
not fit and pays any proceeds separately. If interrupted, ask staff to compare
`pending.json` with `inventory.jsonl`, the saved player and the auction store.
With Treasury escrow, a direct buy saves the buyer's player data before the
receipt closes. If the player disconnects or loses inventory space while paying,
check the collection box. The browse page refreshes after settlement if still open.
An outbid amount goes to the collection box, even on a self-raise.
If a payment needs review, preserve the operation ID and both stores.
Use [financial recovery](https://github.com/PerennialWheat/hibernia-economy/blob/neoforge/economy-explorer/docs/admin/financial-recovery.md)
for the separate shop and auction procedures. Never replay a payment on timeout.

## Maintaining the fork

Keep `src/` and `versions/common/` behavior aligned using the appropriate
version-neutral APIs. Leave generated variants and version declarations alone.
The standalone design notes remain useful when comparing upstream changes.
