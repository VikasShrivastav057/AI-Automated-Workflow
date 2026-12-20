# AIFlow V3 — Portable Desktop & Electron Scaffold

> **Build Note:** Electron, Tauri, and Rust are not installed in the cloud Android build container, so native `.exe`, `.dmg`, and `.AppImage` installers are **not built here**. Both a working portable Node.js launcher and an Electron packaging scaffold are included.

## Option A — Portable Launcher (Runs Immediately with Node.js >= 22.5)
```bash
node desktop-server/launcher.js
```
Data is stored outside the code folder:
- **Windows:** `%APPDATA%\AIFlow`
- **macOS:** `~/Library/Application Support/AIFlow`
- **Linux:** `~/.local/share/aiflow` (or `$XDG_DATA_HOME/aiflow`)

## Option B — Build Native OS Installers (Trusted Desktop Machine)
```bash
cd desktop-server/electron
npm install
npm run dist
```
- Upgrades overwrite only application binaries inside the install directory; SQLite database, workflows, execution logs, and SHA-256 backups remain untouched inside `app.getPath("userData")/aiflow-data`.
- Windows NSIS explicitly sets `deleteAppDataOnUninstall: false`.
