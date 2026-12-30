# Agentic

An Android app that shows several AI chat accounts (Muse, ChatGPT, Claude, Gemini, Flow) in a grid, with one prompt box.

## Install
1. Wait for the **Build APK** run in the Actions tab to finish.
2. Open **Releases** on your phone and download `agentic.apk`.
3. Allow your browser to install unknown apps, then open the file.

Needs Android 8+ and an up-to-date Android System WebView.

## Notes
- Each account has its own WebView profile, so logins stay separate.
- The prompt box fills chats. You tap send.
- Gemini and Flow may refuse sign-in inside the app. The arrow button opens them in your browser.
- Scripted filling and multiple accounts may break a site's terms. Check them and use your own accounts.
- Builds are signed with a key kept in the Actions cache. If GitHub drops the cache (after about a week without builds), uninstall before updating; logins are lost. Add a permanent signing key before relying on it.
