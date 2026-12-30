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
export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    if (request.method === 'OPTIONS') return json({});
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
