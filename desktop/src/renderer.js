const SERVICES = [
  { id:'MUSE', label:'Muse', url:'https://muse.ai/', host:'muse.ai' },
  { id:'CHATGPT', label:'ChatGPT', url:'https://chatgpt.com/', host:'chatgpt.com' },
  { id:'CLAUDE', label:'Claude', url:'https://claude.ai/', host:'claude.ai' },
  { id:'GEMINI', label:'Gemini', url:'https://gemini.google.com/app', host:'gemini.google.com' },
  { id:'FLOW', label:'Flow', url:'https://labs.google/fx/tools/flow', host:'labs.google' },
];
const store = JSON.parse(localStorage.getItem('agentic-desktop') || '{}');
store.agent ||= 'FLOW';
store.accounts ||= SERVICES.flatMap(s => [{ id: s.id.toLowerCase()+'-1', service:s.id, name:s.label+' 1', profile:'', send:false }]);
store.active ||= {};
store.google ||= [];
store.mode ||= 'proxy-off';
store.proxyRules ||= '';
store.workerSend ??= true;
store.hideBox ||= {};
store.oauthClientId ||= '';
const save = () => localStorage.setItem('agentic-desktop', JSON.stringify(store));
const $ = id => document.getElementById(id);
const view = $('view');
let attachments = []; // {name,mime,dataUrl}
const service = () => SERVICES.find(s => s.id === store.agent);
const accounts = () => store.accounts.filter(a => a.service === store.agent);
const active = () => accounts().find(a => a.id === store.active[store.agent]) || accounts()[0];
const partitionOf = a => 'persist:' + (a.profile || a.id);

function render() {
  $('agentSelect').innerHTML = SERVICES.map(s =>
    `<option value="${s.id}" ${s.id===store.agent?'selected':''}>${s.label}</option>`).join('');
  $('subtitle').textContent = `${service().label} · one brain, ${accounts().length} account(s) · ${store.mode==='proxy'?'Proxy':'Direct'}`;
  $('directBtn').className = store.mode==='proxy' ? '' : 'on';
  $('proxyBtn').className = store.mode==='proxy' ? 'on' : '';
  $('accounts').innerHTML = accounts().map(a => `
    <div class="card ${active()&&a.id===active().id?'open':''}" data-id="${a.id}">
      <button class="send ${a.send?'on':''}" data-send="${a.id}">Send</button>
      <b>${a.name}</b><small>${active()&&a.id===active().id?'● Open below':'Tap to open'}</small>
    </div>`).join('') + `<div class="card" id="addCard"><b>+ Add account</b><small>Separate login</small></div>`;
  document.querySelectorAll('.card[data-id]').forEach(c => c.onclick = e => {
    if (e.target.dataset.send) return;
    store.active[store.agent] = c.dataset.id; save(); openActive();
  });
  document.querySelectorAll('[data-send]').forEach(b => b.onclick = () => {
    const a = store.accounts.find(x => x.id === b.dataset.send); a.send = !a.send; save(); render();
  });
  $('addCard').onclick = () => {
    const n = accounts().length + 1;
    const a = { id: store.agent.toLowerCase()+'-'+Date.now(), service:store.agent,
      name: service().label+' '+n, profile:'', send:true };
    store.accounts.push(a); store.active[store.agent] = a.id; save(); openActive();
  };
  const ticked = accounts().filter(a => a.send);
  $('fillLabel').textContent = ticked.length ? 'Fill: ' + ticked.map(a=>a.name).join(', ') : 'Fill: tick Send on an account above';
  $('modeBtn').textContent = store.workerSend ? 'Fill + send' : 'Fill only';
  $('chips').innerHTML = attachments.map((f,i) =>
    `<span class="chip">${f.mime.startsWith('image/')?`<img src="${f.dataUrl}">`:''}${f.name}<button data-rm="${i}">✕</button></span>`).join('');
  document.querySelectorAll('[data-rm]').forEach(b => b.onclick = () => { attachments.splice(+b.dataset.rm,1); render(); });
  window.agenticDesktop.registerPartitions(store.accounts.map(partitionOf));
}
function openActive() {
  const a = active(); if (!a) return;
  $('paneTitle').textContent = service().label;
  $('paneStatus').textContent = a.name;
  view.setAttribute('partition', partitionOf(a));
  view.src = service().url;
  render();
}
$('agentSelect').onchange = e => { store.agent = e.target.value; save(); openActive(); };
$('reloadBtn').onclick = () => view.reload();
$('fullBtn').onclick = () => document.querySelector('main').requestFullscreen();
$('eyeBtn').onclick = async () => {
  store.hideBox[store.agent] = !store.hideBox[store.agent]; save();
  await applyHideBox();
};
async function applyHideBox() {
  const hide = !!store.hideBox[store.agent];
  await view.executeJavaScript(`(function(){
    document.querySelectorAll('[data-agentic-hidden]').forEach(e=>{e.removeAttribute('data-agentic-hidden');e.style.removeProperty('display')});
    if (!${hide}) { if(window.__ah){window.__ah.disconnect();window.__ah=null;} return true; }
    function hideBox(){
      var boxes=[...document.querySelectorAll('textarea,[contenteditable="true"],[contenteditable=""],[role="textbox"]')];
      var el=boxes[boxes.length-1]; if(!el) return;
      var node=el;
      for(var i=0;i<6&&node.parentElement;i++){var p=node.parentElement,r=p.getBoundingClientRect();
        if(r.width>innerWidth*.7&&r.height<280)node=p;else break;}
      node.setAttribute('data-agentic-hidden','1');node.style.setProperty('display','none','important');
    }
    hideBox();
    if(!window.__ah){window.__ah=new MutationObserver(hideBox);window.__ah.observe(document.body,{childList:true,subtree:true});}
    return true;})()`).catch(()=>{});
}
view.addEventListener('did-finish-load', applyHideBox);

// Attach multiple images/files
$('attachBtn').onclick = () => $('fileInput').click();
$('fileInput').onchange = e => {
  [...e.target.files].forEach(file => {
    const reader = new FileReader();
    reader.onload = () => { attachments.push({name:file.name,mime:file.type||'application/octet-stream',dataUrl:reader.result}); render(); };
    reader.readAsDataURL(file);
  });
  e.target.value = '';
};
// Voice prompt (Web Speech where available)
$('micBtn').onclick = () => {
  const SR = window.SpeechRecognition || window.webkitSpeechRecognition;
  if (!SR) { alert('Voice recognition is not available in this desktop build.'); return; }
  const rec = new SR(); rec.lang = 'en-US'; rec.interimResults = true;
  rec.onresult = e => {
    $('prompt').value = [...e.results].map(r => r[0].transcript).join(' ');
  };
  rec.start();
};
$('modeBtn').onclick = () => { store.workerSend = !store.workerSend; save(); render(); };

// Worker: attach + fill (+send) each ticked account of the active agent, attachment-only allowed.
const FILL_JS = text => `(function(t){
  document.querySelectorAll('[data-agentic-hidden]').forEach(e=>{e.removeAttribute('data-agentic-hidden');e.style.removeProperty('display')});
  var boxes=[...document.querySelectorAll('textarea,[contenteditable="true"],[contenteditable=""],[role="textbox"]')]
    .filter(e=>{var r=e.getBoundingClientRect();return r.width>80&&r.height>10});
  var el=boxes[boxes.length-1]; if(!el) return false;
  el.focus();
  if(el.tagName==='TEXTAREA'||el.tagName==='INPUT'){
    var setter=Object.getOwnPropertyDescriptor(Object.getPrototypeOf(el),'value').set;
    setter.call(el,t);
  } else { document.execCommand('selectAll',false,null); document.execCommand('insertText',false,t); }
  el.dispatchEvent(new InputEvent('input',{bubbles:true,inputType:'insertText',data:t}));
  el.dispatchEvent(new Event('change',{bubbles:true}));
  return true;})(${JSON.stringify(text)})`;
const SEND_JS = `(function(){
  var btns=[...document.querySelectorAll('button,[role="button"]')].filter(b=>{
    var l=((b.getAttribute('aria-label')||'')+' '+(b.getAttribute('title')||'')).toLowerCase();
    return /send|submit/.test(l)&&!/voice|mic|stop/.test(l)&&!b.disabled;});
  if(!btns.length) return false; btns[btns.length-1].click(); return true;})()`;
const ATTACH_JS = files => `(function(files){
  var input=document.querySelector('input[type="file"]');
  if(!input){
    var btn=[...document.querySelectorAll('button,[role="button"]')].find(b=>{
      var l=((b.getAttribute('aria-label')||'')+' '+(b.getAttribute('title')||'')).toLowerCase();
      return /attach|upload|add file|add image|add photo/.test(l);});
    if(btn) btn.click(); return 'no-input';
  }
  var dt=new DataTransfer();
  files.forEach(f=>{
    var bin=atob(f.dataUrl.split(',')[1]); var bytes=new Uint8Array(bin.length);
    for(var i=0;i<bin.length;i++)bytes[i]=bin.charCodeAt(i);
    dt.items.add(new File([bytes],f.name,{type:f.mime}));
  });
  input.files=dt.files;
  input.dispatchEvent(new Event('input',{bubbles:true}));
  input.dispatchEvent(new Event('change',{bubbles:true}));
  return input.files.length>=files.length?'ok':'failed';})(${JSON.stringify(files)})`;
const sleep = ms => new Promise(r => setTimeout(r, ms));
$('sendBtn').onclick = async () => {
  const text = $('prompt').value.trim();
  const targets = accounts().filter(a => a.send);
  if (!targets.length) { alert('Tick Send on an account in the active grid first.'); return; }
  if (!text && !attachments.length) { alert('Type a prompt, or attach an image/file to send.'); return; }
  let done = 0, failed = 0;
  for (const target of targets) {
    store.active[store.agent] = target.id; save(); openActive();
    $('workerText').textContent = `Worker: ${target.name}…`;
    await sleep(1800);
    try {
      if (attachments.length) {
        let r = await view.executeJavaScript(ATTACH_JS(attachments));
        for (let i=0;i<6&&r!=='ok';i++){ await sleep(900); r = await view.executeJavaScript(ATTACH_JS(attachments)); }
        if (r!=='ok') throw new Error('attach');
        await sleep(1000);
      }
      if (text) {
        let ok = false;
        for (let i=0;i<12&&!ok;i++){ ok = await view.executeJavaScript(FILL_JS(text)); if(!ok) await sleep(1000); }
        if (!ok) throw new Error('fill');
        await sleep(600);
      }
      if (store.workerSend) {
        const sent = await view.executeJavaScript(SEND_JS);
        if (!sent) throw new Error('send button');
      }
      done++;
    } catch { failed++; }
    await applyHideBox();
  }
  $('workerText').textContent = `Worker ${store.workerSend?'sent':'filled'} ${done} account(s)` + (failed?` · ${failed} failed`:'');
  if (!failed) { $('prompt').value=''; attachments=[]; render(); }
};

// Direct / Proxy + anonymity check
$('directBtn').onclick = async () => { store.mode='direct'; save(); await window.agenticDesktop.setProxy(''); view.reload(); render(); };
$('proxyBtn').onclick = () => { $('proxyRules').value = store.proxyRules; $('proxyDialog').showModal(); };
$('proxyCancel').onclick = () => $('proxyDialog').close();
$('proxySave').onclick = async () => {
  store.proxyRules = $('proxyRules').value.trim(); store.mode='proxy'; save();
  await window.agenticDesktop.registerPartitions(store.accounts.map(partitionOf));
  await window.agenticDesktop.setProxy(store.proxyRules);
  $('proxyDialog').close(); view.reload(); render();
};
$('checkBtn').onclick = async () => {
  $('checkDialog').showModal(); $('checkBody').textContent = 'Checking exit…';
  try {
    const r = await fetch('https://ipapi.co/json/'); const j = await r.json();
    $('checkBody').innerHTML =
      `<b>Mode:</b> ${store.mode==='proxy'?'Proxy':'Direct'}<br><b>Exit IP:</b> ${j.ip}<br>` +
      `<b>Location:</b> ${[j.city,j.region,j.country_name].filter(Boolean).join(', ')}<br>` +
      `<b>Timezone:</b> ${j.timezone}<br><b>Network:</b> ${j.org}<br>` +
      `<span class="muted">Checks exit IP/location/timezone/network. DNS/WebRTC not tested.</span>`;
  } catch { $('checkBody').textContent = 'Exit could not be measured. In Proxy mode pages stay blocked, not Direct.'; }
};

// Google sign-in / OAuth
function renderGoogle() {
  $('googleList').innerHTML = store.google.map(g =>
    `<div class="chip" style="margin:4px 0">${g.label}<button data-serve="${g.id}">Serve to ${active()?.name||'account'}</button></div>`).join('');
  document.querySelectorAll('[data-serve]').forEach(b => b.onclick = () => serveGoogle(b.dataset.serve, false));
}
function serveGoogle(id, signIn) {
  const a = active(); if (!a) return;
  a.profile = id; save(); $('googleDialog').close(); openActive();
  if (signIn) view.src = 'https://accounts.google.com/';
}
$('googleBtn').onclick = () => { renderGoogle(); $('googleDialog').showModal(); };
$('googleClose').onclick = () => $('googleDialog').close();
$('googleAdd').onclick = () => {
  const label = $('googleLabel').value.trim() || 'Google account';
  const g = { id:'google-'+Date.now(), label };
  store.google.push(g); save(); serveGoogle(g.id, true);
};
openActive();

// ---- Logos/icons, brain/memory/prompts/settings, backend OAuth ----
const favicon = host => `https://www.google.com/s2/favicons?domain=${host}&sz=64`;
const G_LOGO = `<svg width="13" height="13" viewBox="0 0 48 48" style="vertical-align:-2px"><path fill="#FFC107" d="M43.6 20.1H42V20H24v8h11.3C33.7 32.7 29.2 36 24 36c-6.6 0-12-5.4-12-12s5.4-12 12-12c3.1 0 5.8 1.2 8 3l5.7-5.7C34.3 6.1 29.3 4 24 4 13 4 4 13 4 24s9 20 20 20 20-9 20-20c0-1.3-.1-2.6-.4-3.9z"/><path fill="#FF3D00" d="M6.3 14.7l6.6 4.8C14.7 15.1 19 12 24 12c3.1 0 5.8 1.2 8 3l5.7-5.7C34.3 6.1 29.3 4 24 4 16.3 4 9.7 8.3 6.3 14.7z"/><path fill="#4CAF50" d="M24 44c5.2 0 9.9-2 13.4-5.2l-6.2-5.2C29.2 35.1 26.7 36 24 36c-5.2 0-9.6-3.3-11.3-8l-6.5 5C9.5 39.6 16 44 24 44z"/><path fill="#1976D2" d="M43.6 20.1H42V20H24v8h11.3c-.8 2.2-2.2 4.2-4.1 5.6l6.2 5.2C36.9 39.2 44 34 44 24c0-1.3-.1-2.6-.4-3.9z"/></svg>`;
document.getElementById('gLogo').innerHTML = G_LOGO;
store.brains ||= {}; store.memories ||= {}; store.prompts ||= []; store.backendToken ||= '';
const brain = () => store.brains[store.agent] || {name:service().label, role:'', instructions:''};
const memories = () => store.memories[store.agent] || [];
function decorateLogos() {
  document.querySelectorAll('.card[data-id] b').forEach(b => {
    if (!b.querySelector('img')) b.innerHTML = `<img src="${favicon(service().host)}" width="16" height="16" style="vertical-align:-3px;border-radius:4px"> ` + b.textContent;
  });
  const t = $('paneTitle');
  t.innerHTML = `<img src="${favicon(service().host)}" width="16" height="16" style="vertical-align:-3px;border-radius:4px"> ${brain().name || service().label}`;
}
const _render = render;
render = function() { _render(); decorateLogos(); };
$('brainBtn').onclick = () => {
  const b = brain();
  $('brainTitle').textContent = service().label + ' brain';
  $('brainName').value = b.name; $('brainRole').value = b.role; $('brainInstructions').value = b.instructions;
  $('brainDialog').showModal();
};
$('brainSave').onclick = () => {
  store.brains[store.agent] = {name:$('brainName').value, role:$('brainRole').value, instructions:$('brainInstructions').value};
  save(); $('brainDialog').close(); render();
};
$('continueBtn').onclick = async () => {
  const b = brain(), mem = memories();
  const text = [b.instructions, mem.slice(0,5).map(m=>m.text).join('\n'), 'Continue from where we stopped.'].filter(Boolean).join('\n\n');
  $('brainDialog').close();
  await view.executeJavaScript(FILL_JS(text)).catch(()=>{});
};
function renderMemory() {
  $('memoryList').innerHTML = memories().length
    ? memories().map((m,i)=>`<div class="chip" style="display:block;margin:4px 0">${m.kind}: ${m.text.slice(0,160)} <button data-delmem="${i}">✕</button></div>`).join('')
    : 'No memory yet. Prompts you send and replies you save appear here.';
  document.querySelectorAll('[data-delmem]').forEach(b=>b.onclick=()=>{memories().splice(+b.dataset.delmem,1);save();renderMemory();});
}
$('memoryBtn').onclick = () => { renderMemory(); $('memoryDialog').showModal(); };
$('saveReplyBtn').onclick = async () => {
  const selected = await view.executeJavaScript('window.getSelection().toString()').catch(()=>'');
  const text = (selected || '').trim() || prompt('Paste the reply to save:') || '';
  if (!text.trim()) return;
  (store.memories[store.agent] ||= []).unshift({kind:'REPLY', text:text.trim(), at:Date.now()});
  save(); renderMemory();
};
$('exportMemoryBtn').onclick = () => {
  const blob = new Blob([memories().map(m=>`${m.kind}: ${m.text}`).join('\n\n')], {type:'text/plain'});
  const a = document.createElement('a'); a.href = URL.createObjectURL(blob);
  a.download = service().label + '-memory.txt'; a.click();
};
$('clearMemoryBtn').onclick = () => { store.memories[store.agent] = []; save(); renderMemory(); };
function renderPrompts() {
  $('promptsList').innerHTML = store.prompts.length
    ? store.prompts.map((p,i)=>`<div class="chip" style="display:block;margin:4px 0"><button data-usep="${i}">Use</button> ${p.slice(0,120)} <button data-delp="${i}">✕</button></div>`).join('')
    : 'No saved prompts yet.';
  document.querySelectorAll('[data-usep]').forEach(b=>b.onclick=()=>{$('prompt').value=store.prompts[+b.dataset.usep];$('promptsDialog').close();});
  document.querySelectorAll('[data-delp]').forEach(b=>b.onclick=()=>{store.prompts.splice(+b.dataset.delp,1);save();renderPrompts();});
}
$('promptsBtn').onclick = $('savedBtn').onclick = () => { renderPrompts(); $('promptsDialog').showModal(); };
$('addPromptBtn').onclick = () => {
  const v = $('newPrompt').value.trim() || $('prompt').value.trim();
  if (v) { store.prompts.unshift(v); save(); $('newPrompt').value=''; renderPrompts(); }
};
$('settingsBtn').onclick = () => {
  $('settingsBody').innerHTML =
    `<b>Agents:</b> Muse, ChatGPT, Claude, Gemini, Flow — many accounts each, separate partitions.<br>` +
    `<b>Worker:</b> ticked accounts of the active agent only, fill only / fill + send, attachment-only send.<br>` +
    `<b>Proxy:</b> ${store.mode==='proxy' ? store.proxyRules : 'Direct'} · anonymity Check in header.<br>` +
    `<b>Google OAuth:</b> backend agentic-auth.mygracepad.workers.dev ${store.backendToken ? '· signed in' : ''}<br>` +
    `<b>Passwords:</b> typed into real sites only, never read or stored.`;
  $('settingsDialog').showModal();
};
// Record sent prompts to memory (wrap send)
const _send = $('sendBtn').onclick;
$('sendBtn').onclick = async () => {
  const text = $('prompt').value.trim();
  await _send();
  if (text) { (store.memories[store.agent] ||= []).unshift({kind:'PROMPT', text, at:Date.now()}); save(); }
};
// Backend Google OAuth
$('googleOAuth').onclick = () => {
  const url = 'https://agentic-auth.mygracepad.workers.dev/oauth/google/start?platform=desktop&return=' +
    encodeURIComponent('http://127.0.0.1:8765/oauth2callback');
  window.open(url, '_blank');
};
if (window.agenticDesktop.onOAuthResult) {
  window.agenticDesktop.onOAuthResult(({token, email}) => {
    if (token) store.backendToken = token; if (email) store.googleProfileEmail = email;
    if (email) {
      let g = store.google.find(x => x.label === email);
      if (!g) { g = {id:'google-'+Date.now(), label:email}; store.google.push(g); }
      save(); serveGoogle(g.id, true);
      alert('Signed in with Google: ' + email);
    }
  });
}
render();

// Google profile beside the (compact) agent selector
function renderProfile() {
  const email = store.googleProfileEmail || (store.google[0] && store.google[0].label) || '';
  $('profileBtn').innerHTML = email
    ? `<span style="display:inline-grid;place-items:center;width:18px;height:18px;border-radius:50%;background:#5b4ee6;color:#fff;font-weight:700">${email[0].toUpperCase()}</span> ${email.split('@')[0]}`
    : G_LOGO + ' Sign in';
}
$('profileBtn').onclick = () => $('googleBtn').click();
const _render2 = render;
render = function() { _render2(); renderProfile(); };
const _oauthCb = window.agenticDesktop.onOAuthResult;
renderProfile();
