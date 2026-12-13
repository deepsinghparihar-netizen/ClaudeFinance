const CACHE = 'claude-save-v1';
const SHELL = ['/index.html', '/manifest.webmanifest', '/icon-192.png', '/icon-512.png'];

self.addEventListener('install', e => {
  e.waitUntil(caches.open(CACHE).then(c => c.addAll(SHELL)));
  self.skipWaiting();
});
self.addEventListener('activate', e => e.waitUntil(self.clients.claim()));

self.addEventListener('fetch', e => {
  const url = new URL(e.request.url);

  // Android share sheet lands here.
  if (e.request.method === 'POST' && url.pathname === '/share') {
    e.respondWith((async () => {
      const form = await e.request.formData();
      const payload = {
        title: form.get('title') || '',
        text: form.get('text') || '',
        url: form.get('url') || ''
      };
      const file = form.get('media');
      const cache = await caches.open('shared');
      if (file && file.size) {
        await cache.put('/shared-file', new Response(file, { headers: { 'Content-Type': file.type, 'X-Name': encodeURIComponent(file.name || 'video') } }));
        payload.hasFile = true;
      }
      await cache.put('/shared-payload', new Response(JSON.stringify(payload)));
      return Response.redirect('/index.html?shared=1', 303);
    })());
    return;
  }

  if (e.request.method !== 'GET' || url.origin !== location.origin) return;
  e.respondWith(
    fetch(e.request).catch(() => caches.match(e.request, { ignoreSearch: true }))
  );
});
