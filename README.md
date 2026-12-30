# Agentic

An Android app for five AI agents (Muse, ChatGPT, Claude, Gemini, Flow). Each agent holds many accounts, each with its own login, and one prompt box fills the chats you choose.

## Install
1. Wait for the **Build APK** run in the Actions tab to finish.
2. Open **Releases** on your phone and download `agentic.apk`.
3. Allow your browser to install unknown apps, then open the file.

Needs Android 8+ and an up-to-date Android System WebView.

## Notes
- Each agent holds many accounts. Each account has its own WebView profile, so logins stay separate, and switching accounts never changes an account id.
- Each agent shows its site's own icon once the site loads, cached on the phone, with a letter until then.
- Agents are bars stacked vertically. Tap a bar to open that agent downward; the others stay as bars, and switching account keeps it open.
- The prompt box fills only the agents you choose (the Send toggle on each bar, or Choose above the box). You tap send in each chat.
- Each agent has a brain (editable name, role and instructions) and memory (prompts filled from Agentic, plus replies you choose to save), stored only on the phone and shared by all its accounts. View, edit, export or delete memory from the agent's Memory screen.
- "Continue here" fills a new account's chat with the instructions, a short summary of memory and where you stopped. You review it and tap send.
- Gemini and Flow may refuse sign-in inside the app. The arrow button opens them in your browser.
- Scripted filling and multiple accounts may break a site's terms. Check them and use your own accounts.
- Builds are signed with a key kept in the Actions cache. If GitHub drops the cache (after about a week without builds), uninstall before updating; logins are lost. Add a permanent signing key before relying on it.
