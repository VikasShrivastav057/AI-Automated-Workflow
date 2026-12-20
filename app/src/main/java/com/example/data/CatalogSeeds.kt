package com.example.data

object CatalogSeeds {
    val nativeConnectors: List<NativeConnectorSeed> = listOf(
        NativeConnectorSeed(
            key = "http_universal",
            name = "HTTP / Universal API",
            category = "API",
            description = "Connect any REST API with Bearer, API Key, Basic, Custom Headers, JSONPath extraction, and SSRF protection.",
            baseUrl = "https://api.example.com",
            authType = "BEARER",
            isBeta = true,
            actions = listOf(
                ConnectorActionDef("req_get", "GET Request", "GET", "/", "Fetch JSON resource safely", SideEffectLevel.READ),
                ConnectorActionDef("req_post", "POST Request", "POST", "/", "Send JSON payload", SideEffectLevel.WRITE),
                ConnectorActionDef("req_patch", "PATCH Request", "PATCH", "/{id}", "Update fields", SideEffectLevel.WRITE),
                ConnectorActionDef("req_delete", "DELETE Request", "DELETE", "/{id}", "Delete record (approval recommended)", SideEffectLevel.DESTRUCTIVE)
            ),
            docsNote = "Priority 1 connector. Blocks loopback, private RFC1918, and cloud metadata IPs."
        ),
        NativeConnectorSeed(
            key = "google_gemini",
            name = "Google Gemini (AI Logic)",
            category = "AI",
            description = "Built-in Firebase AI Logic powered by Gemini with App Check attestation and zero client API keys.",
            baseUrl = "firebase://ai-logic",
            authType = "NONE",
            isBeta = true,
            actions = listOf(
                ConnectorActionDef("gen_text", "Generate & Summarize", "POST", "/generate", "Fast structured AI reasoning", SideEffectLevel.READ),
                ConnectorActionDef("nl_workflow", "NL → Workflow Graph", "POST", "/workflow-gen", "Design multi-step automation graphs", SideEffectLevel.READ),
                ConnectorActionDef("build_conn", "AI Connector Builder", "POST", "/connector-gen", "Parse docs into declarative actions", SideEffectLevel.READ)
            ),
            docsNote = "Active immediately via Firebase AI Logic with automatic transient failover."
        ),
        NativeConnectorSeed(
            key = "openai_byok",
            name = "OpenAI (BYOK)",
            category = "AI",
            description = "Call GPT models directly using your own OpenAI API key encrypted inside the Android Keystore vault.",
            baseUrl = "https://api.openai.com/v1",
            authType = "BEARER",
            isBeta = true,
            actions = listOf(
                ConnectorActionDef("chat_comp", "Chat Completion", "POST", "/chat/completions", "Execute prompt with your BYOK key", SideEffectLevel.READ),
                ConnectorActionDef("list_models", "List Models", "GET", "/models", "Verify key and available models", SideEffectLevel.READ)
            ),
            docsNote = "Add your sk-... key in the Credential Vault. AIFlow never substitutes a platform key."
        ),
        NativeConnectorSeed(
            key = "anthropic_byok",
            name = "Anthropic Claude (BYOK)",
            category = "AI",
            description = "Connect Claude models via official Messages API using your encrypted BYOK key.",
            baseUrl = "https://api.anthropic.com/v1",
            authType = "API_KEY",
            isBeta = false,
            actions = listOf(
                ConnectorActionDef("messages", "Create Message", "POST", "/messages", "Run Claude reasoning step", SideEffectLevel.READ)
            ),
            docsNote = "Requires x-api-key header configured in Vault."
        ),
        NativeConnectorSeed(
            key = "groq_byok",
            name = "Groq (BYOK)",
            category = "AI",
            description = "Ultra-low-latency OpenAI-compatible inference with your own Groq API key.",
            baseUrl = "https://api.groq.com/openai/v1",
            authType = "BEARER",
            isBeta = false,
            actions = listOf(
                ConnectorActionDef("chat", "Fast Inference", "POST", "/chat/completions", "Low-latency model call", SideEffectLevel.READ)
            ),
            docsNote = "Compatible with OpenAI Chat Completions schema."
        ),
        NativeConnectorSeed(
            key = "gmail",
            name = "Gmail",
            category = "COMMUNICATION",
            description = "Read, categorize, extract invoices, draft replies, and send approved messages via Google OAuth.",
            baseUrl = "https://gmail.googleapis.com/gmail/v1",
            authType = "OAUTH2",
            isBeta = true,
            actions = listOf(
                ConnectorActionDef("list_msg", "Search Messages", "GET", "/users/me/messages", "Query inbox threads", SideEffectLevel.READ),
                ConnectorActionDef("draft", "Create Draft", "POST", "/users/me/drafts", "Draft safe reply", SideEffectLevel.WRITE),
                ConnectorActionDef("send", "Send Email", "POST", "/users/me/messages/send", "Requires approval by default", SideEffectLevel.EXTERNAL_MESSAGE)
            ),
            docsNote = "Requires Google Cloud OAuth consent screen with Gmail API enabled."
        ),
        NativeConnectorSeed(
            key = "google_sheets",
            name = "Google Sheets",
            category = "PRODUCTIVITY",
            description = "Read, search, append, and update spreadsheet rows with structured AI outputs.",
            baseUrl = "https://sheets.googleapis.com/v4",
            authType = "OAUTH2",
            isBeta = true,
            actions = listOf(
                ConnectorActionDef("read_rows", "Read Range", "GET", "/spreadsheets/{id}/values/{range}", "Fetch rows", SideEffectLevel.READ),
                ConnectorActionDef("append_row", "Append Row", "POST", "/spreadsheets/{id}/values/{range}:append", "Append extracted data", SideEffectLevel.WRITE)
            ),
            docsNote = "Requires Google Sheets API enabled in your Cloud project."
        ),
        NativeConnectorSeed(
            key = "telegram_bot",
            name = "Telegram Bot",
            category = "COMMUNICATION",
            description = "Send approval alerts, daily digests, and workflow summaries via official Telegram Bot API.",
            baseUrl = "https://api.telegram.org",
            authType = "API_KEY",
            isBeta = true,
            actions = listOf(
                ConnectorActionDef("get_me", "Verify Bot", "GET", "/bot{token}/getMe", "Test bot token validity", SideEffectLevel.READ),
                ConnectorActionDef("send_msg", "Send Message", "POST", "/bot{token}/sendMessage", "Send chat notification", SideEffectLevel.EXTERNAL_MESSAGE)
            ),
            docsNote = "Obtain a bot token from @BotFather and save it in Credential Vault."
        ),
        NativeConnectorSeed(
            key = "google_drive",
            name = "Google Drive",
            category = "PRODUCTIVITY",
            description = "List, upload, and organize files with Google OAuth (drive.file scope).",
            baseUrl = "https://www.googleapis.com/drive/v3",
            authType = "OAUTH2",
            isBeta = false,
            actions = listOf(
                ConnectorActionDef("list_files", "List Files", "GET", "/files", "List accessible Drive files", SideEffectLevel.READ),
                ConnectorActionDef("upload_meta", "Create Metadata", "POST", "/files", "Create Drive file/folder", SideEffectLevel.WRITE)
            ),
            docsNote = "Requires Google Cloud OAuth consent screen with least-privilege drive.file scope."
        ),
        NativeConnectorSeed(
            key = "slack",
            name = "Slack",
            category = "COMMUNICATION",
            description = "Post channel alerts and trigger human approvals with Bot OAuth tokens.",
            baseUrl = "https://slack.com/api",
            authType = "BEARER",
            isBeta = false,
            actions = listOf(
                ConnectorActionDef("post_msg", "Post Message", "POST", "/chat.postMessage", "Notify Slack channel", SideEffectLevel.EXTERNAL_MESSAGE)
            ),
            docsNote = "Use chat:write least-privilege OAuth scope."
        ),
        NativeConnectorSeed(
            key = "discord",
            name = "Discord",
            category = "COMMUNICATION",
            description = "Send channel notifications via Discord Webhook URL or Bot token.",
            baseUrl = "https://discord.com/api/v10",
            authType = "BEARER",
            isBeta = false,
            actions = listOf(
                ConnectorActionDef("post_webhook", "Send Webhook Message", "POST", "/webhooks/{id}/{token}", "Post message to channel", SideEffectLevel.EXTERNAL_MESSAGE)
            ),
            docsNote = "Configure a channel Webhook URL or Bot token in Credential Vault."
        ),
        NativeConnectorSeed(
            key = "notion",
            name = "Notion",
            category = "PRODUCTIVITY",
            description = "Create tasks, sync meeting summaries, and query workspace databases.",
            baseUrl = "https://api.notion.com/v1",
            authType = "BEARER",
            isBeta = false,
            actions = listOf(
                ConnectorActionDef("create_page", "Create Page", "POST", "/pages", "Add task or doc entry", SideEffectLevel.WRITE)
            ),
            docsNote = "Set Notion-Version header to 2022-06-28."
        ),
        NativeConnectorSeed(
            key = "hubspot",
            name = "HubSpot CRM",
            category = "CRM",
            description = "Create contacts, log deals, and sync qualified leads from automated triggers.",
            baseUrl = "https://api.hubapi.com",
            authType = "BEARER",
            isBeta = false,
            actions = listOf(
                ConnectorActionDef("create_contact", "Create Contact", "POST", "/crm/v3/objects/contacts", "Add CRM lead", SideEffectLevel.WRITE)
            ),
            docsNote = "Private App token scoped to crm.objects.contacts.write."
        ),
        NativeConnectorSeed(
            key = "mcp_server",
            name = "MCP Server Client",
            category = "API",
            description = "Connect Model Context Protocol servers with tool discovery, strict permission gating, and call logging.",
            baseUrl = "https://mcp.example.com",
            authType = "BEARER",
            isBeta = false,
            actions = listOf(
                ConnectorActionDef("tools_list", "Discover Tools", "POST", "/tools/list", "List server tools and schemas", SideEffectLevel.READ),
                ConnectorActionDef("tools_call", "Invoke Tool", "POST", "/tools/call", "Run approved MCP tool", SideEffectLevel.WRITE)
            ),
            docsNote = "MCP tools receive bounded scopes and never unrestricted account access."
        ),
        NativeConnectorSeed(
            key = "career_ats",
            name = "Career ATS (Greenhouse / Lever)",
            category = "CAREER",
            description = "Optional Career Agent module connector for public job feeds and user-assisted application tracking.",
            baseUrl = "https://boards-api.greenhouse.io/v1",
            authType = "NONE",
            isBeta = false,
            actions = listOf(
                ConnectorActionDef("list_jobs", "Fetch Public Jobs", "GET", "/boards/{board}/jobs", "Read open roles cleanly", SideEffectLevel.READ)
            ),
            docsNote = "Permitted APIs & user-assisted mode only. Never bypasses CAPTCHA or anti-bot checks."
        )
    )

    val workflowTemplates: List<TemplateDef> = listOf(
        TemplateDef(
            id = "tpl_api_ai_approval",
            name = "Public API → AI Brief → Approval",
            category = "Business",
            description = "Fetch live JSON from a public REST API, summarize with Gemini AI, pause for human approval, then prepare notification.",
            triggerType = "MANUAL",
            nodes = listOf(
                WorkflowNode("n1", NodeType.MANUAL_TRIGGER, "Start with Payload", mapOf("samplePayload" to """{"topic":"Daily engineering status"}""")),
                WorkflowNode("n2", NodeType.HTTP_REQUEST, "Fetch REST Data", mapOf("method" to "GET", "url" to "https://jsonplaceholder.typicode.com/posts/1", "jsonPath" to "$.title")),
                WorkflowNode("n3", NodeType.AI_PROMPT, "Gemini Summary", mapOf("prompt" to "Summarize this update in 2 concise executive bullets and highlight any action items: {{n2.body}}")),
                WorkflowNode("n4", NodeType.APPROVAL_GATE, "Review Before Sending", mapOf("message" to "Approve sending executive brief: {{n3.output}}")),
                WorkflowNode("n5", NodeType.TELEGRAM_NOTIFY, "Notify Telegram", mapOf("chatId" to "", "text" to "{{n3.output}}"))
            ),
            edges = listOf(
                WorkflowEdge("e1", "n1", "n2"),
                WorkflowEdge("e2", "n2", "n3"),
                WorkflowEdge("e3", "n3", "n4"),
                WorkflowEdge("e4", "n4", "n5")
            )
        ),
        TemplateDef(
            id = "tpl_invoice_extractor",
            name = "Invoice Email → Extract → Sheets",
            category = "Email",
            description = "Parse incoming invoice text with AI into vendor, number, amount, and due date, then route to Google Sheets after review.",
            triggerType = "GMAIL",
            nodes = listOf(
                WorkflowNode("n1", NodeType.GMAIL_TRIGGER, "New Invoice Email", mapOf("query" to "subject:invoice has:attachment", "samplePayload" to """{"subject":"Invoice #INV-4092 from CloudOps Inc - $1,240.00 due Dec 30","body":"Total: $1,240.00 USD. Due Date: 2026-12-30. Account: Ops."}""")),
                WorkflowNode("n2", NodeType.AI_PROMPT, "Extract Invoice JSON", mapOf("prompt" to "Extract invoiceNumber, vendor, amount, currency, and dueDate as compact JSON from: {{n1.body}}")),
                WorkflowNode("n3", NodeType.IF_CONDITION, "High Value Check", mapOf("left" to "{{n2.output}}", "operator" to "contains", "right" to "1,240")),
                WorkflowNode("n4", NodeType.APPROVAL_GATE, "Approve Ledger Entry", mapOf("message" to "Confirm invoice entry before appending: {{n2.output}}")),
                WorkflowNode("n5", NodeType.SHEETS_APPEND, "Append Invoice Row", mapOf("sheetId" to "invoices-2026", "range" to "Sheet1!A:E", "row" to "{{n2.output}}"))
            ),
            edges = listOf(
                WorkflowEdge("e1", "n1", "n2"),
                WorkflowEdge("e2", "n2", "n3"),
                WorkflowEdge("e3", "n3", "n4", "true"),
                WorkflowEdge("e4", "n4", "n5")
            )
        ),
        TemplateDef(
            id = "tpl_webhook_lead",
            name = "Webhook Lead → Qualify → Draft Reply",
            category = "CRM",
            description = "Qualify inbound webhook leads with AI scoring, draft a personalized response, and hold at approval gate.",
            triggerType = "WEBHOOK",
            nodes = listOf(
                WorkflowNode("n1", NodeType.WEBHOOK_TRIGGER, "Inbound Lead Hook", mapOf("path" to "/hooks/leads", "samplePayload" to """{"name":"Maya Lin","company":"Vertex Labs","message":"Looking to automate invoice triage and Slack alerts for 40 people."}""")),
                WorkflowNode("n2", NodeType.AI_PROMPT, "Qualify & Draft Reply", mapOf("prompt" to "Score lead fit (1-10), identify key automation needs, and write a concise warm reply draft for: {{n1.body}}")),
                WorkflowNode("n3", NodeType.APPROVAL_GATE, "Approve Outbound Email", mapOf("message" to "Review lead reply before sending: {{n2.output}}")),
                WorkflowNode("n4", NodeType.GMAIL_SEND, "Send Reply Draft", mapOf("to" to "lead@example.com", "subject" to "Re: Automating with AIFlow", "body" to "{{n2.output}}"))
            ),
            edges = listOf(
                WorkflowEdge("e1", "n1", "n2"),
                WorkflowEdge("e2", "n2", "n3"),
                WorkflowEdge("e3", "n3", "n4")
            )
        ),
        TemplateDef(
            id = "tpl_career_jd",
            name = "Career Agent: JD Match & Prep",
            category = "Career",
            description = "Optional Career module: evaluate a public job description against your real skills with strict factual accuracy.",
            triggerType = "MANUAL",
            nodes = listOf(
                WorkflowNode("n1", NodeType.MANUAL_TRIGGER, "Paste Job Description", mapOf("samplePayload" to """{"role":"Senior AI Product Manager","requirements":"Workflow automation, LLM evals, API platforms, cross-functional roadmap."}""")),
                WorkflowNode("n2", NodeType.AI_PROMPT, "Strict Gap & Prep Analysis", mapOf("prompt" to "Analyze this role factually without inventing experience. Return top strengths to highlight, gaps to verify, and 3 interview prep questions: {{n1.body}}")),
                WorkflowNode("n3", NodeType.TRANSFORM_JSON, "Format Prep Card", mapOf("template" to "Career Prep Summary:\n{{n2.output}}"))
            ),
            edges = listOf(
                WorkflowEdge("e1", "n1", "n2"),
                WorkflowEdge("e2", "n2", "n3")
            )
        )
    )
}
