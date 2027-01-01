package io.wutz.apollo.data.ws

/** JSON-RPC method name constants used with [HermesWsClient.send]. */
object WsMethods {
    // ── Session ───────────────────────────────────────────────────────────
    const val SESSION_LIST = "session.list"
    const val SESSION_ACTIVE_LIST = "session.active_list"
    const val SESSION_STATUS = "session.status"
    const val SESSION_RESUME = "session.resume"
    const val SESSION_CREATE = "session.create"
    const val SESSION_INTERRUPT = "session.interrupt"
    const val SESSION_REDIRECT = "session.redirect"
    const val SESSION_STEER = "session.steer"
    const val SESSION_DELETE = "session.delete"
    const val SESSION_BRANCH = "session.branch"
    const val SESSION_BRANCH_WHOLE = "session.branch_whole"
    const val SESSION_COMPRESS = "session.compress"

    /** Hermes 0.22.7 and newer: every session edit, fenced by revision. Replaces compress and branch. */
    const val SESSION_MUTATE = "session.mutate"

    /** Hermes 0.22.7 and newer: replaces the [SESSION_USAGE] request (the event of that name stays). */
    const val SESSION_STATS = "session.stats"

    /** Replay recorded events newer than client's last-seen seq for a session. */
    const val SESSION_EVENTS_SINCE = "session.events.since"

    /** Live context-window occupancy for the chat meter (desktop-mirror). */
    const val SESSION_CONTEXT_BREAKDOWN = "session.context_breakdown"

    /** Lifetime usage snapshot (calls, token totals, compression count). */
    const val SESSION_USAGE = "session.usage"

    // ── Checkpoint rollback (issue #36) ───────────────────────────────────
    const val ROLLBACK_LIST = "rollback.list"
    const val ROLLBACK_DIFF = "rollback.diff"
    const val ROLLBACK_RESTORE = "rollback.restore"
    const val PROFILES_CONFIGURE = "profiles.configure"
    const val PROFILES_LIST = "profiles.list"
    const val MODEL_OPTIONS = "model.options"

    // ── Projects ──────────────────────────────────────────────────────────

    /** Named workspaces (id, name, color, folders) used to label history rows. */
    const val PROJECTS_LIST = "projects.list"
    const val PROJECTS_CREATE = "projects.create"
    const val PROJECTS_UPDATE = "projects.update"
    const val PROJECTS_DELETE = "projects.delete"
    const val PROJECTS_ARCHIVE = "projects.archive"
    const val PROJECTS_ADD_FOLDER = "projects.add_folder"
    const val PROJECTS_REMOVE_FOLDER = "projects.remove_folder"
    const val PROJECTS_SET_PRIMARY = "projects.set_primary"
    const val PROJECTS_DISCOVER_REPOS = "projects.discover_repos"

    // ── Interaction ───────────────────────────────────────────────────────
    const val PROMPT_SUBMIT = "prompt.submit"
    const val PROMPT_BTW = "prompt.btw"
    const val CLARIFY_RESPOND = "clarify.respond"
    const val APPROVAL_RESPOND = "approval.respond"

    /** Ack that the client rendered a pending approval (desktop parity). */
    const val APPROVAL_RECEIVED = "approval.received"

    /** List unresolved approvals for a session (reconnect replay). */
    const val APPROVAL_PENDING = "approval.pending"
    const val SUDO_RESPOND = "sudo.respond"
    const val SECRET_RESPOND = "secret.respond"

    // ── Credential Vault (issue #1090) ────────────────────────────────────
    const val VAULT_UNLOCK_RESPOND = "vault.unlock.respond"
    const val VAULT_SAVE_LOGIN_RESPOND = "vault.save_login.respond"
    const val VAULT_CODE_RESPOND = "vault.code.respond"
    const val VAULT_LIST = "vault.list"
    const val VAULT_SOURCES = "vault.sources"
    const val VAULT_SOURCE_SET = "vault.source.set"
    const val VAULT_UNLOCK = "vault.unlock"
    const val VAULT_LOCK = "vault.lock"

    // ── Heartbeat & Latency (issue #1017) ──────────────────────────────────

    /** Ultra-lightweight liveness check and round-trip latency measurement. */
    const val PING = "ping"

    /** Inline WebSocket read-loop ping, bypasses server thread pool dispatch. */
    const val GATEWAY_PING = "gateway.ping"
    const val CLIENT_CAPABILITIES = "client.capabilities"

    // ── Commands catalog ──────────────────────────────────────────────────
    const val COMMANDS_CATALOG = "commands.catalog"
    const val COMMAND_DISPATCH = "command.dispatch"
    const val SLASH_EXEC = "slash.exec"

    /** Path and `@`-reference completions for the composer. */
    const val COMPLETE_PATH = "complete.path"
    const val CONFIG_GET = "config.get"
    const val CONFIG_SET = "config.set"

    /** Set or clear the user's emoji reaction on a stored message row. */
    const val MESSAGE_REACT = "message.react"

    // ── Attachments ───────────────────────────────────────────────────────

    /** Upload image bytes (base64) from a remote client. */
    const val IMAGE_ATTACH_BYTES = "image.attach_bytes"

    /** Stage a non-image file (data URL) for agent access. */
    const val FILE_ATTACH = "file.attach"

    // ── Background process manager (issue #532) ──────────────────────────

    /** List background processes owned by the active session. */
    const val PROCESS_LIST = "process.list"

    /** Kill a single background process (scoped to the active session). */
    const val PROCESS_KILL = "process.kill"

    /** Kill every background process in the gateway registry (`/stop`, global). */
    const val PROCESS_STOP = "process.stop"

    // ── Subagents (issue #1089) ───────────────────────────────────────────

    /** List active subagents and delegations for a session. */
    const val SUBAGENT_LIST = "subagent.list"

    /** Rolling tail snapshot of a subagent's live execution transcript. */
    const val SUBAGENT_TAIL = "subagent.tail"

    /** Hard-interrupt one live child owned by the session (`found` is false when it already finished). */
    const val SUBAGENT_INTERRUPT = "subagent.interrupt"

    /** Queue course-correction text into one live child owned by the session. */
    const val SUBAGENT_STEER = "subagent.steer"

    // ── Connectors (issue #1091) ───────────────────────────────────────────

    const val CONNECTION_RESPOND = "connection.respond"
    const val CONNECTORS_OPERATION_WAKE = "connectors.operation.wake"
    const val CONNECTORS_OPERATION_STATUS = "connectors.operation.status"

    /** List available third-party connectors and authorization state for a session. */
    const val CONNECTORS_LIST = "connectors.list"

    /** Initiate or restart authorization flow for one or more connectors. */
    const val CONNECTORS_CONNECT = "connectors.connect"
    const val CONNECTORS_CATALOG = "connectors.catalog"
    const val CONNECTORS_ACCOUNTS = "connectors.accounts"
    const val CONNECTORS_ACCOUNTS_REMOVE = "connectors.accounts.remove"

    /** Hermes v0.22.0; an older gateway answers -32601. */
    const val CONNECTORS_ACCOUNTS_RENAME = "connectors.accounts.rename"
    const val CONNECTORS_TOOLS = "connectors.tools"
    const val CONNECTORS_POLICY_GET = "connectors.policy.get"
    const val CONNECTORS_POLICY_SET = "connectors.policy.set"

    // ── Plugins ───────────────────────────────────────────────────────────
    const val PLUGINS_MANAGE = "plugins.manage"

    // ── Billing / subscription (issue #628) ─────────────────────────────
    // Adopted from the backend release audit (hermes-agent 0bf44d557..614dc194e).
    // `credits.view` was REMOVED upstream; these replace it. `usage.bars`
    // surfaces the same usage data the legacy credits block rendered.

    /** Current subscription/plan state. Fail-open: logged-out → {logged_in:false}. */
    const val SUBSCRIPTION_STATE = "subscription.state"

    /** Chargeless effect quote for a target subscription type. */
    const val SUBSCRIPTION_PREVIEW = "subscription.preview"

    /** Schedule a downgrade or cancellation. */
    const val SUBSCRIPTION_CHANGE = "subscription.change"

    /** Resume a cancelled/paused subscription. */
    const val SUBSCRIPTION_RESUME = "subscription.resume"

    /** Upgrade — hits POST /api/billing/subscription/upgrade (prorate + charge). */
    const val SUBSCRIPTION_UPGRADE = "subscription.upgrade"

    /** Usage bars (token/cost breakdown the legacy credits block rendered). */
    const val USAGE_BARS = "usage.bars"

    // ── Profile-scoped method set ────────────────────────────────────────
    // Methods that the TUI gateway resolves against the per-profile
    // HERMES_HOME / state.db when `params.profile` is present.
    //
    // Two categories on the server:
    //   (a) @_profile_scoped (method_ctx.py) — binds HERMES_HOME via
    //       ContextVar for the handler's lifetime.
    //   (b) Manual params.get("profile") / _profile_db(params) — opens
    //       the named profile's state.db explicitly.
    //
    // This set is the union of both.  Only methods the mobile app
    // actually calls are listed (pet.* are included for completeness
    // since they read per-profile config).  The set is intentionally an
    // explicit allowlist: unknown / new methods default to un-scoped,
    // which is safe — the server ignores an unrecognised `profile` key.

    /**
     * Methods whose server handler reads `params["profile"]` to resolve the
     * correct per-profile data.  Used by [WsProfileParams] to decide which
     * RPCs get the active profile injected automatically.
     */
    val PROFILE_SCOPED_METHODS: Set<String> =
        setOf(
            // Category (b): manual params.get("profile") / _profile_db
            // Evidence: methods_session.py lines 42, 164, 232, 317, 845
            SESSION_CREATE, // session.create
            SESSION_LIST, // session.list
            MODEL_OPTIONS, // model.options: @_profile_scoped
            CONNECTORS_CATALOG,
            CONNECTORS_ACCOUNTS,
            CONNECTORS_ACCOUNTS_REMOVE,
            CONNECTORS_ACCOUNTS_RENAME,
            CONNECTORS_TOOLS,
            CONNECTORS_POLICY_GET,
            CONNECTORS_POLICY_SET,
            SESSION_RESUME, // session.resume
            SESSION_DELETE, // session.delete
            SESSION_STATUS, // session.status
            // session.most_recent uses _profile_db(params) too, but
            // mobile doesn't call it; documented for completeness.
            // Category (a): @_profile_scoped decorator
            // Evidence: methods_session.py @_profile_scoped at each @method
            // Binds HERMES_HOME so config/skills/pets resolve to the
            // focused profile.
            CONFIG_GET, // methods_config.py: @method("config.get") + @_profile_scoped
            CONFIG_SET, // methods_config_set.py: @method("config.set") + @_profile_scoped
            "verification.status", // line 282
            PROJECTS_LIST, // methods_projects.py: @_registry.profile_scoped
            PROJECTS_CREATE, // same decorator (_projects_method) for every projects.* RPC
            PROJECTS_UPDATE,
            PROJECTS_DELETE,
            PROJECTS_ARCHIVE,
            PROJECTS_ADD_FOLDER,
            PROJECTS_REMOVE_FOLDER,
            PROJECTS_SET_PRIMARY,
            PROJECTS_DISCOVER_REPOS,
            PLUGINS_MANAGE, // methods_tools.py: @_scoped_rpc
            VAULT_LIST, // methods_vault.py: @_profile_scoped on every vault.* handler below
            VAULT_SOURCES,
            VAULT_SOURCE_SET,
            VAULT_UNLOCK,
            VAULT_LOCK,
            COMMANDS_CATALOG, // methods_tools.py: _session_home_scope(..., profile=params.get("profile"))
            "pet.info", // line 1253
            "pet.info.meta", // line 1279
            "pet.cells", // line 1302
            "pet.gallery", // line 1407
            "pet.select", // line 1490
            "pet.remove", // line 1517
            "pet.export", // line 1547
            "pet.rename", // line 1574
            "pet.thumb", // line 1612
            "pet.disable", // line 1647
            "pet.scale", // line 1661
        )
}
