"use strict";

/**
 * Electron Desktop Shell Scaffold for AIFlow V3.
 * NOTE: Electron is not installed in the AI Studio build container.
 * Run `npm install && npm run dist` inside desktop-server/electron on a desktop build machine.
 */

const path = require("node:path");
const { app, BrowserWindow, shell } = require("electron");
const { createAiflowServer } = require("../server");

let aiflowHost = null;
let mainWindow = null;

async function startEmbeddedHost() {
  // Store SQLite & backups inside Electron's upgrade-safe userData directory
  const dataDir = path.join(app.getPath("userData"), "aiflow-data");
  aiflowHost = createAiflowServer({
    dataDir,
    allowedOrigins: "http://127.0.0.1:4321",
  });
  const addr = await aiflowHost.start(0, "127.0.0.1");
  return `http://127.0.0.1:${addr.port}`;
}

app.whenReady().then(async () => {
  const hostUrl = await startEmbeddedHost();
  mainWindow = new BrowserWindow({
    width: 1280,
    height: 820,
    minWidth: 900,
    minHeight: 620,
    title: "AIFlow Desktop",
    webPreferences: {
      contextIsolation: true,
      nodeIntegration: false,
      sandbox: true,
      webSecurity: true,
    },
  });

  // Prevent navigation outside the local loopback host
  mainWindow.webContents.setWindowOpenHandler(({ url }) => {
    if (url.startsWith("https://")) shell.openExternal(url);
    return { action: "deny" };
  });
  mainWindow.webContents.on("will-navigate", (event, targetUrl) => {
    if (!targetUrl.startsWith(hostUrl)) event.preventDefault();
  });

  await mainWindow.loadURL(hostUrl);
});

app.on("before-quit", async (event) => {
  if (aiflowHost) {
    event.preventDefault();
    const host = aiflowHost;
    aiflowHost = null;
    await host.close();
    app.quit();
  }
});

app.on("window-all-closed", () => {
  if (process.platform !== "darwin") app.quit();
});
