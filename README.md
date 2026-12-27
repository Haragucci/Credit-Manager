
# CreditManager

[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-blue.svg)](LICENSE)
![Minecraft](https://img.shields.io/badge/Minecraft-1.21.11-green)
![Java](https://img.shields.io/badge/Java-21-orange)
![Fabric](https://img.shields.io/badge/Modloader-Fabric-blue)
![Version](https://img.shields.io/badge/Version-1.3.1--beta-yellow)

**An open-source, client-side financial management mod for Minecraft.**

[English](README.md) | [Deutsch](README.de.md)

## Overview

CreditManager is a client-side Fabric mod designed to simplify
financial management within Minecraft multiplayer economy communities,
particularly OPSUCHT.net.

It provides an integrated solution for managing debts, receivables,
monetary payments, item-based payments, transaction logs and financial
statistics directly within Minecraft.

The project aims to replace manual bookkeeping with a reliable,
structured and privacy-conscious local solution, with a strong focus
on data integrity, performance and maintainability.

## Features

- Debt and receivable management with amounts, due dates and notes
- Monetary and item-based payment tracking
- Automatic payment log detection
- Searchable transaction history with pagination
- Advanced deal status filters and archived entries
- Local financial statistics
- Dark, light and customizable themes
- Persistent local database
- Automated backup and recovery mechanisms
- Legacy data migration
- Protection against concurrent database access

## Screenshots

### Main Menu

![Main Menu](docs/images/main-menu-preview.png)

### Deal Management

![Deal Management](docs/images/deal-screen-preview.png)

### Payment Logs

![Payment Logs](docs/images/paylogs-preview.png)

## Compatibility

| Component | Version |
|---|---|
| CreditManager | 1.3.1-beta |
| Minecraft | 1.21.11 |
| Java | 21 |
| Fabric Loader | 0.18.4 or newer |
| Fabric API | 0.141.3+1.21.11 |
| Fabric Loom | 1.16.3 |
| H2 Database | 2.3.230 |

## Installation

1. Install [Fabric Loader](https://fabricmc.net/use/installer/).
2. Install the compatible [Fabric API](https://modrinth.com/mod/fabric-api).
3. Place the compiled CreditManager JAR in your Minecraft `mods` folder.
4. Launch Minecraft using Fabric.

## Usage

Open the CreditManager interface using one of the following commands:

```text
/cm
/CreditManager
/OpCreditManager
```

The interface provides access to deals, payments, payment logs,
statistics and settings.

## Architecture and Data Integrity

CreditManager uses an embedded H2 database to persist application data
locally without requiring an external database server.

The storage architecture prioritizes reliability, non-destructive
recovery and protection against accidental data loss.

### Persistent Storage

Application data is stored in the persistent instance directory:

`CreditManagerLogs/`

For LabyMod installations, this directory is located outside the
replaceable `overlay/` directory.

Deals, payments, events and payment logs are stored in:

`creditmanager.mv.db`

H2 is embedded directly in the release artifact using Jar-in-Jar
packaging.

### Backup and Recovery

- Validated ZIP backups containing backup manifests
- Instance-isolated backup mirrors outside the primary data directory
- Independent backup catalogs and retention policies
- Separation between recoverable backups and forensic snapshots
- Revision-bound asynchronous backup checkpoints
- Non-destructive recovery workflows
- Quarantine of existing databases before restoration

### Database Protection

An exclusive process lock prevents concurrent Minecraft processes
from accessing the same database in write mode.

Database and storage identities are validated to detect missing,
inconsistent or unexpectedly replaced storage.

The protection system distinguishes between the following states:

- `HEALTHY`
- `LOCAL_ONLY`
- `MIRROR_ONLY`
- `DEGRADED`
- `CRITICAL`

Critical storage failures can restrict new write operations after
a bounded grace period while preserving previously committed
database transactions.

Unreadable or unexpectedly empty databases trigger a recovery
interface instead of silently creating replacement data.

### Data Migration

Legacy JSON files are automatically migrated to the H2 database
and archived rather than deleted.

### Privacy

CreditManager stores its financial records locally.

Item-based payments are documentation only. The mod does not
transfer items to multiplayer servers.

## Development

### Requirements

- Java Development Kit 21
- Git
- Gradle Wrapper

### Clone the Repository

```bash
git clone https://github.com/Haragucci/Credit-Manager.git
cd Credit-Manager
```

### Build

Windows:

```powershell
.\gradlew.bat build
```

Linux and macOS:

```bash
./gradlew build
```

### Automated Release Validation

```powershell
.\gradlew.bat clean test verifyAmountParser check build remapJar verifyReleaseJar verifyNoDevCommandsInRelease verifyReadmeVersion
```

### Performance Tests

```powershell
.\gradlew.bat performanceTest --project-prop=creditmanager.performanceTests=true
```

Releases require additional manual Fabric, OPSUCHT, recovery and
GUI validation.

See [Release Validation](docs/RELEASE_VALIDATION.md) for the complete
release checklist and SHA-256 verification procedure.

## Project Goals

CreditManager aims to provide a dependable open-source foundation
for financial management within Minecraft economy communities.

Future development priorities include:

- Improved compatibility with future Minecraft and Fabric versions
- Expanded automated test coverage
- Continuous performance optimization
- Improved accessibility and user experience
- Further improvements to database reliability and recovery
- Better documentation and contributor onboarding
- Sustainable and maintainable software architecture

## Contributing

Contributions, bug reports, feature requests and technical feedback
are welcome.

If you encounter an issue or have an improvement suggestion, please
open an issue in the GitHub repository.

Before submitting substantial changes, consider opening an issue
to discuss the proposed implementation.

Contributions must comply with the project's license.

## License

Copyright (C) 2026 Haragucci / Tilljan

CreditManager is licensed under the GNU General Public License
version 3.0 (GPL-3.0-only).

You may use, modify and redistribute this software under the terms
of the GPL-3.0.

See the [LICENSE](LICENSE) file for the complete license text.

## Disclaimer

CreditManager is an independent, unofficial community project.

It is not affiliated with, endorsed by or officially associated
with OPSUCHT.net, Mojang Studios, Microsoft or Fabric.

Minecraft and related trademarks belong to their respective owners.
