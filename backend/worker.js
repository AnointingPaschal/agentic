// Agentic auth backend (Cloudflare Worker).
// Google OAuth lives here: client secret never ships in mobile/desktop apps.
// Secrets (Worker secrets): GOOGLE_CLIENT_ID, GOOGLE_CLIENT_SECRET, SESSION_SECRET
// Optional vars: ALLOWED_RETURN (comma list of return URL prefixes)
const enc = new TextEncoder();
const b64url = buf => btoa(String.fromCharCode(...new Uint8Array(buf))).replace(/\+/g,'-').replace(/\//g,'_').replace(/=+$/,'');
const json = (obj, status=200) => new Response(JSON.stringify(obj), {status, headers:{'content-type':'application/json','access-control-allow-origin':'*','access-control-allow-headers':'authorization,content-type','access-control-allow-methods':'GET,POST,OPTIONS'}});
async function hmac(secret, data) {
  const key = await crypto.subtle.importKey('raw', enc.encode(secret), {name:'HMAC',hash:'SHA-256'}, false, ['sign']);
  return b64url(await crypto.subtle.sign('HMAC', key, enc.encode(data)));
}
async function issueSession(env, user) {
  const payload = b64url(enc.encode(JSON.stringify({sub:user.sub,email:user.email,name:user.name||'',picture:user.picture||'',exp:Math.floor(Date.now()/1000)+60*60*24*30})));
  return payload + '.' + await hmac(env.SESSION_SECRET || 'dev-secret-change-me', payload);
}
async function verifySession(env, token) {
  if (!token || !token.includes('.')) return null;
  const [payload, sig] = token.split('.');
  if (await hmac(env.SESSION_SECRET || 'dev-secret-change-me', payload) !== sig) return null;
  const data = JSON.parse(atob(payload.replace(/-/g,'+').replace(/_/g,'/')));
  return data.exp > Date.now()/1000 ? data : null;
}
async function googleUserFromIdToken(env, idToken) {
  // Verify with Google's tokeninfo endpoint (checks signature + expiry).
  const r = await fetch('https://oauth2.googleapis.com/tokeninfo?id_token=' + encodeURIComponent(idToken));
  if (!r.ok) return null;
  const info = await r.json();
  if (env.GOOGLE_CLIENT_ID && info.aud !== env.GOOGLE_CLIENT_ID) return null;
  return { sub: info.sub, email: info.email, name: info.name, picture: info.picture };
}

const page = (title, body) => new Response(`<!doctype html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>${title} · Agentic</title><style>body{font-family:system-ui,sans-serif;margin:0;background:#f6f7fb;color:#171a26}main{max-width:720px;margin:0 auto;padding:48px 20px}h1{font-size:34px}p,li{line-height:1.65;color:#3c4257}a{color:#5b4ee6}.card{background:#fff;border:1px solid #e3e6f2;border-radius:20px;padding:24px}</style></head><body><main><div class="card"><h1>${title}</h1>${body}<p><a href="/">Home</a> · <a href="/privacy">Privacy Policy</a> · <a href="/terms">Terms of Service</a></p></div></main></body></html>`, {headers:{'content-type':'text/html;charset=utf-8'}});

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    if (request.method === 'OPTIONS') return json({});
    if (url.pathname === '/') return page('Agentic', '<p>Agentic is a multi-account workspace for AI agents (Muse, ChatGPT, Claude, Gemini and Flow) on Android and desktop. Each agent has one shared brain and memory across its accounts, and one prompt box can send to the accounts you choose.</p><p>Sign in with Google to use your own Gmail account in Agentic.</p><p>Contact: <a href="mailto:onespiritgate@gmail.com">onespiritgate@gmail.com</a></p>');
    if (url.pathname === '/privacy') return page('Privacy Policy', '<p>Agentic uses Google Sign-In only to identify your account (name, email address and profile picture). We do not read your Gmail, Drive or other Google data.</p><p>Your agent brain, memory, prompts and account logins stay on your own device. The Agentic backend only verifies your Google identity and issues a session token for the app; it does not store your Google password, and it does not sell or share your personal information.</p><p>To delete your data, delete the app data on your device or contact <a href="mailto:onespiritgate@gmail.com">onespiritgate@gmail.com</a>.</p>');
    if (url.pathname === '/terms') return page('Terms of Service', '<p>By using Agentic you agree to use it lawfully and only with accounts that belong to you. You are responsible for your own accounts with third-party AI services and for following their terms.</p><p>Agentic is provided as-is, without warranty. Contact: <a href="mailto:onespiritgate@gmail.com">onespiritgate@gmail.com</a></p>');
    if (url.pathname === '/health') return json({ok:true, service:'agentic-auth', oauthConfigured: !!(env.GOOGLE_CLIENT_ID && env.GOOGLE_CLIENT_SECRET)});
    if (url.pathname === '/oauth/google/start') {
      if (!env.GOOGLE_CLIENT_ID) return json({error:'GOOGLE_CLIENT_ID secret not set on backend'}, 503);
      const state = b64url(enc.encode(JSON.stringify({
        returnTo: url.searchParams.get('return') || 'agentic://oauth',
        platform: url.searchParams.get('platform') || 'mobile',
        nonce: crypto.randomUUID(),
      })));
      const auth = new URL('https://accounts.google.com/o/oauth2/v2/auth');
      auth.searchParams.set('client_id', env.GOOGLE_CLIENT_ID);
      auth.searchParams.set('redirect_uri', url.origin + '/oauth/google/callback');
      auth.searchParams.set('response_type', 'code');
      auth.searchParams.set('scope', 'openid email profile');
      auth.searchParams.set('access_type', 'offline');
      auth.searchParams.set('prompt', 'select_account');
      auth.searchParams.set('state', state);
      return Response.redirect(auth.toString(), 302);
    }
    if (url.pathname === '/oauth/google/callback') {
      const code = url.searchParams.get('code');
      let state = {};
      try { state = JSON.parse(atob((url.searchParams.get('state')||'').replace(/-/g,'+').replace(/_/g,'/'))); } catch {}
      if (!code) return json({error:'missing code'}, 400);
      const tokenRes = await fetch('https://oauth2.googleapis.com/token', {
        method:'POST', headers:{'content-type':'application/x-www-form-urlencoded'},
        body: new URLSearchParams({
          code, client_id: env.GOOGLE_CLIENT_ID, client_secret: env.GOOGLE_CLIENT_SECRET,
          redirect_uri: url.origin + '/oauth/google/callback', grant_type:'authorization_code',
        }),
      });
      const tokens = await tokenRes.json();
      if (!tokens.id_token) return json({error:'token exchange failed', detail: tokens.error || 'unknown'}, 502);
      const user = await googleUserFromIdToken(env, tokens.id_token);
      if (!user) return json({error:'id token verification failed'}, 401);
      const session = await issueSession(env, user);
      const returnTo = state.returnTo || 'agentic://oauth';
      const sep = returnTo.includes('?') ? '&' : '?';
      return Response.redirect(returnTo + sep + 'token=' + encodeURIComponent(session) + '&email=' + encodeURIComponent(user.email||''), 302);
    }
    if (url.pathname === '/oauth/google/verify' && request.method === 'POST') {
      const { idToken } = await request.json().catch(() => ({}));
      if (!idToken) return json({error:'idToken required'}, 400);
      const user = await googleUserFromIdToken(env, idToken);
      if (!user) return json({error:'invalid id token'}, 401);
      return json({ token: await issueSession(env, user), user });
    }
    if (url.pathname === '/me') {
      const user = await verifySession(env, (request.headers.get('authorization')||'').replace('Bearer ',''));
      return user ? json({user}) : json({error:'unauthorized'}, 401);
    }
    return json({error:'not found'}, 404);
  }
};
