# AIFlow Web Cloud Mode (free-tier setup)

The Vercel project can run the same AIFlow request handler with a persistent Turso Cloud SQLite database. The local desktop server remains available and keeps its own data. No automatic data migration occurs.

## Activate cloud mode
1. In Vercel Marketplace, add **Turso Cloud → Turso** on the **Free** plan and connect its database to the existing `desktop-server` project. Verify the provider is not charging you.
2. Vercel should inject `TURSO_DATABASE_URL` and `TURSO_AUTH_TOKEN` into the **Production** environment. Treat the token as a secret; never commit it.
3. In project Settings → Environment Variables, add `AIFLOW_ADMIN_EMAIL` (the administrator's email) and a new unique, strong `AIFLOW_ADMIN_PASSWORD` (at least 12 characters, sensitive). Do not reuse or commit previous passwords. These are used to initialize a new database; subsequent deploys never reset existing passwords unless an operator explicitly requests a one-use rotation.
4. Redeploy production. The existing site automatically detects a healthy same-origin cloud backend. Log in using the cloud admin credentials you configured.
5. Registration starts disabled on new cloud databases to protect your free quota. The administrator can enable registration via the authenticated `PUT /api/admin/config` endpoint.

## Rotate the cloud administrator password
In Production environment settings, set a new sensitive `AIFLOW_ADMIN_PASSWORD` (12+ characters) and a fresh random 32-character lowercase hexadecimal `AIFLOW_ADMIN_PASSWORD_ROTATION_ID`. Redeploy and check the health endpoint. The password is hashed, existing administrator sessions and recovery tokens are revoked, and the rotation ID is recorded atomically so later cold starts cannot repeat it. Remove the rotation ID after verification. Never commit the password.

## Desktop mode
Start the same desktop launcher you normally use so your existing data directory does not change. For the hosted web interface to connect to it, configure `AIFLOW_ALLOWED_ORIGINS` with the production URL and the local origins. Choose Desktop mode on the web page, and use your trusted loopback or private HTTPS endpoint. Never expose the local port directly to the internet.

## What the free tier does not provide
Vercel functions are not an always-running scheduler. Cloud manual workflows and webhook requests require active database configuration; persistent background schedules need a separately configured scheduler/worker within its own free-tier limits. No public website bot can guarantee access to arbitrary websites. Third-party connector credentials, permission scopes, and live endpoint implementations must be configured and verified e.g. Groq's API key is not included. Connectors that report CONFIGURATION_REQUIRED or PREVIEW_ONLY have not delivered an external action.

## Verification
`node --test test/*.test.js` uses isolated test databases. The cloud-mode test exercises async SQL operations, admin bootstrap, auth, workflow execution, restart persistence and backup payload storage using a local SQLite protocol double. Actual Turso integration verification requires the configured database.

## Alternative Gmail sending with Google Apps Script
A private Apps Script web app can be deployed as its owner with MailApp send-only permission. Set three production-only server environment variables: `GMAIL_BRIDGE_URL` (the deployed script.google.com macros /exec URL), `GMAIL_BRIDGE_OWNER` (the designated active AIFlow super admin's email), and `GMAIL_BRIDGE_SECRET` (a shared random 64-character hexadecimal secret). Never commit the actual values. The endpoint must independently validate the HMAC-SHA256 of the exact payload string, require a short timestamp window and a unique nonce, reject unauthorized recipients, and return a signed-request delivery reference only after MailApp succeeds. Activate through Integrations; the server verifies a signed ping first. Disconnect removes the local activation flag; revoke Google permissions or archive the script deployment to revoke external authorization. This option is for self-email only, not general Gmail access; no inbox read or attachments. The ordinary OAuth connector remains available when configured.

### Expanded Gmail (optional)
`GMAIL_BRIDGE_V2_URL` is a second private, signed Apps Script deployment with only Gmail read-only and MailApp send permissions. The owner can search the inbox (up to ten matching previews), create Gmail-count workflows, and generate reply drafts using Groq only after explicitly approving the selected email preview for transmission. The external send composer binds a one-use, five-minute approval token to the exact recipient, subject, and body; the original automated sending path remains self-email-only. The cloud scheduler still requires a configured worker for automatic execution. No general inbox modification, delete, bulk forwarding, or automatic external sending is enabled.
