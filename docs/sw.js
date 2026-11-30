/* Manav · service worker: çevrimdışı önbellek + bildirimler */

const V='manav-v2',SHELL=['./','index.html','manifest.webmanifest','icon-192.png','icon-512.png','apple-touch-icon.png'];

self.addEventListener('install',e=>{e.waitUntil(caches.open(V).then(c=>Promise.all(SHELL.map(u=>c.add(u).catch(()=>{})))).then(()=>self.skipWaiting()))});

self.addEventListener('activate',e=>{e.waitUntil(caches.keys().then(k=>Promise.all(k.filter(x=>x!==V).map(x=>caches.delete(x)))).then(()=>self.clients.claim()))});

self.addEventListener('fetch',e=>{const r=e.request;if(r.method!=='GET')return;const u=new URL(r.url);

 if(u.origin===location.origin){

  if(r.mode==='navigate'){e.respondWith(fetch(r).then(x=>{if(x.ok){const c=x.clone();caches.open(V).then(h=>h.put('index.html',c))}return x}).catch(()=>caches.match('index.html').then(x=>x||caches.match('./'))));return}

  e.respondWith(caches.match(r).then(h=>{const n=fetch(r).then(x=>{if(x.ok){const c=x.clone();caches.open(V).then(k=>k.put(r,c))}return x}).catch(()=>h);return h||n}));return}

 if(/(^|\.)(fonts\.googleapis\.com|fonts\.gstatic\.com)$/.test(u.hostname)){

  e.respondWith(caches.match(r).then(h=>h||fetch(r).then(x=>{if(x.ok||x.type==='opaque'){const c=x.clone();caches.open(V).then(k=>k.put(r,c))}return x}).catch(()=>h)))}});

self.addEventListener('notificationclick',e=>{const n=e.notification,d=n.data||{},a=e.action==='done'?'done':e.action==='snooze'?'snooze':'open';n.close();

 e.waitUntil((async()=>{const cl=await clients.matchAll({type:'window',includeUncontrolled:true});

  if(d.id){if(cl.length){const c=cl.find(x=>x.visibilityState==='visible')||cl[0];c.postMessage({type:'task',id:d.id,act:a});if(a==='open'){try{await c.focus()}catch(_){}}return}

   await clients.openWindow('./?task='+encodeURIComponent(d.id)+'&act='+a);return}

  if(cl.length){try{await cl[0].focus()}catch(_){}}else await clients.openWindow('./')})())});

self.addEventListener('message',e=>{const d=e.data||{};if(d.type=='cfg')e.waitUntil(caches.open('cfg').then(c=>c.put('cfg',new Response(JSON.stringify(d)))))});

self.addEventListener('push',e=>e.waitUntil((async()=>{let list=[];try{const c=await(await caches.open('cfg')).match('cfg'),cfg=c&&await c.json();if(cfg)list=(await(await fetch(cfg.base+'/push/due?h='+cfg.h)).json()).list||[]}catch(_){}

if(!list.length)list=[{title:'Hatırlatma',body:'Bekleyen görevin var',id:''}];

for(const x of list)await self.registration.showNotification(x.title,{body:x.body,tag:'t'+x.id,icon:'icon-192.png',badge:'icon-192.png',vibrate:[200,100,200],requireInteraction:true,renotify:true,data:{id:x.id},actions:[{action:'done',title:'Yapıldı'},{action:'snooze',title:'10 dk ertele'}]})})()));
