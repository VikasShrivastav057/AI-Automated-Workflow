# AIFlow V3 — Live Integration Activation Guide

All external integrations stay in **MOCK** or **CONFIGURATION REQUIRED** mode until credentials are explicitly supplied via environment variables (or AI Studio **Secrets**).

| Integration | Required Env Var | Verification Command |
|---|---|---|
| **Groq (Primary AI)** | `GROQ_API_KEY` | `node scripts/integrations/verify-groq-live.js` |
| **OpenAI (Optional)** | `OPENAI_API_KEY` | Configure env var and point adapter endpoint |
| **Anthropic (Optional)** | `ANTHROPIC_API_KEY` | Configure env var and point adapter endpoint |
| **Gmail** | `GMAIL_OAUTH_TOKEN` (`gmail.send`, `gmail.readonly`) | Set token in trusted host env |
| **Google Sheets** | `GOOGLE_SHEETS_OAUTH_TOKEN` (`spreadsheets`) | Set token in trusted host env |
| **Google Drive** | `GOOGLE_DRIVE_OAUTH_TOKEN` (`drive.file`) | Set token in trusted host env |
| **Telegram** | `TELEGRAM_BOT_TOKEN` | Set token from `@BotFather` |
| **Slack** | `SLACK_BOT_TOKEN` (`chat:write`) | Set bot token in trusted host env |
| **Discord** | `DISCORD_WEBHOOK_URL` | Set dedicated test-channel webhook URL |
| **PostgreSQL** | `POSTGRES_DSN` | Install `pg` driver on trusted host; use parameterized queries |
| **MySQL** | `MYSQL_DSN` | Install `mysql2` driver on trusted host; use parameterized queries |
| **Supabase** | `SUPABASE_SERVICE_KEY` | Set project URL + scoped key in trusted host env |

**Safety Rules**
- Never commit live tokens, OAuth secrets, or database DSNs.
- Always run first against disposable sandbox accounts and test channels.
- Never use real customer records or send unsolicited messages.
