# Agentic Desktop (Electron)

Desktop version of Agentic: active-agent selector, horizontal account grid,
account pane below, one prompt box, Agent Worker (fill only / fill + send,
active agent's ticked accounts only), multi image/file attach with thumbnails,
attachment-only send, voice prompt where Web Speech is available, hide site
chat box, Direct/Proxy switch, anonymity check, saved Google sign-ins served
across grid accounts, and Google OAuth (Desktop client ID) identity flow.

Each account keeps its own Electron partition (`persist:<account>`), so
logins stay separate. A saved Google sign-in is a shared partition served to
any account.

Run: `npm install && npm start`
Build: `npm run dist:win` / `dist:mac` / `dist:linux`
GitHub Actions builds Windows (.exe), macOS (.dmg, unsigned) and Linux
(.AppImage) on every push touching `desktop/`.
