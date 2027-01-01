(function(){try{
var TZ='America/New_York';
var OrigDTF=Intl.DateTimeFormat;
function DTF(l,o){o=o||{};if(!o.timeZone)o.timeZone=TZ;return new OrigDTF(l||'en-US',o);}
DTF.prototype=OrigDTF.prototype;DTF.supportedLocalesOf=OrigDTF.supportedLocalesOf;
Intl.DateTimeFormat=DTF;
try{var ro=OrigDTF.prototype.resolvedOptions;OrigDTF.prototype.resolvedOptions=function(){var r=ro.call(this);r.timeZone=TZ;r.locale='en-US';return r;};}catch(e){}
try{Date.prototype.getTimezoneOffset=function(){var d=this;var s=new OrigDTF('en-US',{timeZone:TZ,timeZoneName:'shortOffset'}).format(d);var m=s.match(/GMT([+-]\d+)(?::(\d+))?/);if(!m)return 300;var off=parseInt(m[1])*60+(m[2]?parseInt(m[2])*(parseInt(m[1])<0?-1:1):0);return -off;};}catch(e){}
try{Object.defineProperty(navigator,'language',{get:function(){return 'en-US';}});Object.defineProperty(navigator,'languages',{get:function(){return ['en-US','en'];}});}catch(e){}
// WebRTC shield: no STUN, no host/srflx candidates ever leave the page.
try{
var OrigRTC=window.RTCPeerConnection||window.webkitRTCPeerConnection;
if(OrigRTC){
 function ShieldedRTC(cfg,con){cfg=cfg||{};cfg.iceServers=[];cfg.iceTransportPolicy='relay';var pc=new OrigRTC(cfg,con);
  var origAdd=pc.addEventListener.bind(pc);
  pc.addEventListener=function(type,fn,opt){if(type==='icecandidate'){return origAdd(type,function(ev){if(ev.candidate&&ev.candidate.candidate&&!/typ relay/.test(ev.candidate.candidate))return;fn(ev);},opt);}return origAdd(type,fn,opt);};
  try{Object.defineProperty(pc,'onicecandidate',{set:function(fn){pc.addEventListener('icecandidate',fn);},get:function(){return null;}});}catch(e){}
  var origSet=pc.setConfiguration&&pc.setConfiguration.bind(pc);
  if(origSet)pc.setConfiguration=function(c){c=c||{};c.iceServers=[];c.iceTransportPolicy='relay';return origSet(c);};
  return pc;}
 ShieldedRTC.prototype=OrigRTC.prototype;
 window.RTCPeerConnection=ShieldedRTC;window.webkitRTCPeerConnection=ShieldedRTC;
}
}catch(e){}
try{if(navigator.mediaDevices&&navigator.mediaDevices.enumerateDevices){var ed=navigator.mediaDevices.enumerateDevices.bind(navigator.mediaDevices);navigator.mediaDevices.enumerateDevices=function(){return ed().then(function(ds){return ds.map(function(d){return{kind:d.kind,label:'',deviceId:'',groupId:''};});});};}}catch(e){}
}catch(e){}})();
