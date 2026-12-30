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
  $('oauthClientId').value = store.oauthClientId;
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
$('googleOAuth').onclick = () => {
  const clientId = $('oauthClientId').value.trim();
  if (!clientId.endsWith('.apps.googleusercontent.com')) {
    alert('Paste your Desktop OAuth Client ID first (Google Cloud Console → Credentials → Desktop app).');
    return;
  }
  store.oauthClientId = clientId; save();
  const redirect = 'http://127.0.0.1:8765/oauth2callback';
  const url = 'https://accounts.google.com/o/oauth2/v2/auth?client_id=' + encodeURIComponent(clientId) +
    '&redirect_uri=' + encodeURIComponent(redirect) +
    '&response_type=code&scope=' + encodeURIComponent('openid email profile') +
    '&access_type=offline&prompt=select_account';
  window.open(url, '_blank');
  alert('Google OAuth opened in your browser. After approving, add the same Google email below with "Add + sign in" — the saved profile then serves that sign-in to every grid account.');
};
openActive();
