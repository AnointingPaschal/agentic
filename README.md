# Agentic

An Android app for five AI agents — Muse, ChatGPT, Claude, Gemini and Flow.
Each agent holds many accounts, each with its own login, and one shared
prompt box fills the chats you choose. You review and tap send.

## Install

1. Wait for the **Build APK** run in the Actions tab to finish.
2. Open **Releases** on your phone and download `agentic.apk`.
3. Allow your browser to install unknown apps, then open the file.

Needs Android 8+ and an up-to-date Android System WebView (separate logins
use WebView profiles).

## Agents and accounts

- The five agents are vertical panes in a grid (1 large column, or 2 side
  by side): site icon, agent name, active account and status (loading,
  ready, or couldn't load) above each live chat.
- Expand an agent to focus it as one full vertical pane; the others stay
  alive in the grid.
- Each agent holds many accounts. Add and switch accounts from the
  bottom-sheet modal in the pane header. Each account has its own WebView profile, so
  logins stay separate, and an existing account's id never changes, so
  updates and migration do not lose logins.
- Each agent shows its site's own icon once the site loads, cached on the
  phone, with a letter until then.

## Shared prompt and Agent Worker

- Choose who receives it with the **Send** toggle on each pane, or
  **Choose** above the prompt box.
- Tap the prompt button and the **Agent Worker** runs the job across the
  chosen agents one at a time, with a live status strip, a Worker panel
  (per-agent state and log), retry for failures, and cancel.
- **Fill only** (default): the Worker fills each chat and stops; you tap
  send in each chat. **Fill + send**: after your tap, the Worker also
  clicks each site's own send button. The Worker never starts on its own.
- If a chat cannot be filled yet (for example, you still need to sign in),
  that agent is marked failed, the prompt is copied, and you can retry.

## Brain and memory

Stored only on the phone, separate for each agent, and shared by all of that
agent's accounts:

- **Brain**: editable name, role and instructions (agent menu, or Accounts).
- **Memory**: prompts filled from Agentic, plus replies you choose to save
  (select text in the chat, then **Save a reply**, review it, and save).
  View, edit, export (share or copy) and delete memory from the agent's
  Memory screen.
- **Continue here**: after switching account, or any time from the agent
  menu, this fills the chat with the instructions, a short summary of
  memory and where you stopped. You review it and tap send.

## Notes

- You type passwords into the real sites. Agentic never reads or stores
  passwords or cookies, and it does not fake the browser identity
  (no user-agent override).
- Gemini and Flow may refuse sign-in inside the app. The arrow button opens
  them in your browser.
- Scripted filling and multiple accounts may break a site's terms. Check
  them and use your own accounts.
- Builds are signed with one key kept in the Actions cache
  (`agentic-signing-v2`), so updates install over the old app. If GitHub
  drops the cache (after about a week without builds), uninstall before
  updating; logins are lost. Add a permanent signing key before relying on
  it.
