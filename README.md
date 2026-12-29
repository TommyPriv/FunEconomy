# FunEconomy

A standalone Paper economy plugin for FunSMP with SQLite storage, Vault support and optional PlaceholderAPI integration.

[![FunEconomy Build](https://github.com/TommyPriv/FunEconomy/actions/workflows/build.yml/badge.svg)](https://github.com/TommyPriv/FunEconomy/actions/workflows/build.yml)

## Compatibility

- Paper 26.4.1
- Java 25
- Geyser/Floodgate: compatible through standard Bukkit commands and chat
- Vault and PlaceholderAPI are optional

## Features

- UUID-based player accounts stored in SQLite
- Configurable starting and maximum balances
- Player payments, balance lookup and paginated baltop
- Admin give, take, set, reset and reload commands
- Vault Economy provider sharing the same account database
- PlaceholderAPI expansion `funeconomy`
- MiniMessage messages with the FunSMP prefix
- German number formatting by default

## Installation

1. Build with `mvn -B clean verify` or download the JAR from the GitHub Actions artifact.
2. Put `FunEconomy.jar` in the server's `plugins` directory.
3. Optionally install Vault and PlaceholderAPI.
4. Start the server and edit `plugins/FunEconomy/config.yml`.

## Player commands

| Command | Permission | Description |
|---|---|---|
| `/money` | `funeconomy.money` | Show your balance |
| `/money <player>` | `funeconomy.money.others` | Show another balance |
| `/pay <player> <amount>` | `funeconomy.pay` | Send coins |
| `/baltop [page]` | `funeconomy.baltop` | Show richest accounts |
| `/eco` | `funeconomy.admin` | Show economy help |

## Admin commands

| Command | Permission |
|---|---|
| `/eco give <player> <amount>` | `funeconomy.admin.give` |
| `/eco take <player> <amount>` | `funeconomy.admin.take` |
| `/eco set <player> <amount>` | `funeconomy.admin.set` |
| `/eco reset <player>` | `funeconomy.admin.reset` |
| `/eco reload` | `funeconomy.admin.reload` |

## Permissions

| Permission | Default | Description |
|---|---|---|
| `funeconomy.money` | true | Own balance |
| `funeconomy.money.others` | op | View other balances |
| `funeconomy.pay` | true | Transfer coins |
| `funeconomy.baltop` | true | View leaderboard |
| `funeconomy.admin` | op | Economy help access |
| `funeconomy.admin.give` | op | Give coins |
| `funeconomy.admin.take` | op | Take coins |
| `funeconomy.admin.set` | op | Set balance |
| `funeconomy.admin.reset` | op | Reset account |
| `funeconomy.admin.reload` | op | Reload config |

## PlaceholderAPI

Identifier: `funeconomy`

| Placeholder | Description |
|---|---|
| `%funeconomy_balance%` | Formatted player balance |
| `%funeconomy_balance_formatted%` | Formatted player balance |
| `%funeconomy_balance_raw%` | Raw decimal balance |
| `%funeconomy_currency%` | Currency name |
| `%funeconomy_currency_symbol%` | Currency symbol |
| `%funeconomy_baltop_position%` | Player ranking position |
| `%funeconomy_baltop_1_name%` through `%funeconomy_baltop_10_name%` | Top player names |
| `%funeconomy_baltop_1_balance%` through `%funeconomy_baltop_10_balance%` | Raw top balances |
| `%funeconomy_baltop_1_balance_formatted%` through `%funeconomy_baltop_10_balance_formatted%` | Formatted top balances |
| `%funeconomy_payments_received%` | Received payment count |
| `%funeconomy_payments_sent%` | Sent payment count |

## Vault

When Vault is installed, FunEconomy registers a Vault Economy provider. Vault-compatible plugins use the same SQLite-backed accounts as FunEconomy commands; no separate economy is created. Vault is not required to run the plugin.

## Configuration

The default configuration is generated at `plugins/FunEconomy/config.yml`.

| Setting | Default | Purpose |
|---|---:|---|
| `settings.currency-name` | Coins | Currency name |
| `settings.currency-symbol` | Coins | Placeholder symbol |
| `settings.starting-balance` | 500 | New account balance (supports decimals when enabled) |
| `settings.max-balance` | 1000000000 | Maximum balance (supports decimals when enabled) |
| `settings.decimal-places` | 0 | Monetary precision |
| `database.file` | economy.db | SQLite file |
| `formatting.locale` | de_DE | Formatting locale |
| `formatting.grouping-separator` | . | Thousands separator |
| `formatting.decimal-separator` | , | Decimal separator |
| `formatting.currency-suffix` | " Coins" | Display suffix |
| `pay.enabled` | true | Enable payments |
| `pay.minimum-amount` | 1 | Minimum payment (supports decimals when enabled) |
| `pay.maximum-amount` | 100000000 | Maximum payment (supports decimals when enabled) |

Messages are configurable under `messages`. The default prefix is white “Fun”, cyan “SMP”, and a dark-gray separator.

## Number formatting

Default German formatting: `1.000 Coins`, `10.000 Coins`, `1.500.000 Coins`. Set decimal places and separators in the formatting section.

## Database

SQLite is stored in the plugin data folder. Accounts are keyed by UUID and store the last name, balance, creation/update timestamps and payment counters. Prepared statements and SQL transactions are used for balance changes and player-to-player transfers. Back up `economy.db` with the server stopped.

## Build

Requires Maven and JDK 25:

```bash
mvn -B clean verify
```

The shaded output is `target/FunEconomy.jar`. GitHub Actions builds on pushes to `main` and `develop`, pull requests to `main`, and manual dispatch, then uploads the plugin JAR as an artifact.

## Geyser compatibility

Commands and messages use standard Bukkit chat APIs. Floodgate and Geyser are not dependencies.

## Support

Report bugs and feature requests at [GitHub Issues](https://github.com/TommyPriv/FunEconomy/issues).
