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

- The five agents are horizontal bars stacked vertically: site icon, agent
  name, active account and status (loading, ready, or couldn't load).
- Tap a bar to open that agent downward into the free space. The other
  agents stay as bars, and their chats stay alive while closed.
- Each agent holds many accounts. Switch accounts from the open agent's
  header; it stays open. Each account has its own WebView profile, so
  logins stay separate, and an existing account's id never changes, so
  updates and migration do not lose logins.
- Each agent shows its site's own icon once the site loads, cached on the
  phone, with a letter until then.

## Shared prompt

- Choose who receives it with the **Send** toggle on each bar, or **Choose**
  above the prompt box.
- The prompt box fills the chosen chats. It never sends: you tap send in
  each chat. If a chat cannot be filled yet (for example, you still need to
  sign in), the prompt is copied so you can paste it.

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
