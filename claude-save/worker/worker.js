// Claude Save backend. Runs free on Cloudflare Workers.
// Secrets to set: GEMINI_API_KEY, GROQ_API_KEY, APP_TOKEN
// Optional var: GEMINI_MODEL (default gemini-2.5-flash)

const CATEGORIES = [
  'AI and Tools',
  'Scripts and Writing',
  'Video Editing',
  'Ashram Video Templates',
  'Articles and Reading',
  'Ideas and Inspiration',
  'Other'
];

const CORS = {
  'Access-Control-Allow-Origin': '*',
  'Access-Control-Allow-Headers': 'Content-Type, X-App-Token, X-File-Name',
  'Access-Control-Allow-Methods': 'GET, POST, OPTIONS'
};
const json = (o, s = 200) => new Response(JSON.stringify(o), { status: s, headers: { ...CORS, 'Content-Type': 'application/json' } });

export default {
  async fetch(req, env) {
    if (req.method === 'OPTIONS') return new Response(null, { headers: CORS });
    if (env.APP_TOKEN && req.headers.get('X-App-Token') !== env.APP_TOKEN) return json({ error: 'Wrong token' }, 401);
    const path = new URL(req.url).pathname;
    try {
      if (path === '/extract') return json(await extract(new URL(req.url).searchParams.get('url')));
      if (path === '/transcribe-url') return json(await transcribeUrl(env, new URL(req.url).searchParams.get('media')));
      if (path === '/transcribe-file') return json(await transcribeBlob(env, await req.blob(), decodeURIComponent(req.headers.get('X-File-Name') || 'video.mp4')));
      if (path === '/analyze') return json(await analyze(env, await req.json()));
      return json({ ok: true, categories: CATEGORIES });
    } catch (e) {
      return json({ error: String(e.message || e) }, 500);
    }
  }
};

const meta = (html, prop) => {
  const re = new RegExp(`<meta[^>]+(?:property|name)=["']${prop}["'][^>]*content=["']([^"']*)["']|<meta[^>]+content=["']([^"']*)["'][^>]*(?:property|name)=["']${prop}["']`, 'i');
  const m = html.match(re);
  return m ? decode(m[1] || m[2] || '') : '';
};
const decode = s => s.replace(/&amp;/g, '&').replace(/&quot;/g, '"').replace(/&#39;|&#x27;/g, "'").replace(/&lt;/g, '<').replace(/&gt;/g, '>').replace(/&#064;/g, '@');

async function extract(url) {
  if (!/^https?:\/\//.test(url || '')) throw new Error('Bad URL');
  const isIG = /instagram\.com/.test(url);
  const res = await fetch(url, {
    redirect: 'follow',
    headers: { 'User-Agent': isIG ? 'facebookexternalhit/1.1' : 'Mozilla/5.0 (Linux; Android 14; Pixel 7) AppleWebKit/537.36 Chrome/124 Mobile Safari/537.36', 'Accept-Language': 'en' }
  });
  const html = await res.text();
  const out = {
    platform: isIG ? 'instagram' : /youtube\.com|youtu\.be/.test(url) ? 'youtube' : 'web',
    title: meta(html, 'og:title') || (html.match(/<title[^>]*>([^<]*)/i) || [])[1] || '',
    description: meta(html, 'og:description') || meta(html, 'description'),
    image: meta(html, 'og:image'),
    videoUrl: meta(html, 'og:video:secure_url') || meta(html, 'og:video') || '',
    siteName: meta(html, 'og:site_name'),
    text: ''
  };
  if (!isIG) {
    // Crude readable-text extraction for articles.
    const body = (html.match(/<article[\s\S]*?<\/article>/i) || [html])[0]
      .replace(/<(script|style|nav|footer|header|aside|noscript)[\s\S]*?<\/\1>/gi, ' ')
      .replace(/<[^>]+>/g, ' ');
    out.text = decode(body).replace(/\s+/g, ' ').trim().slice(0, 20000);
  }
  return out;
}

async function transcribeUrl(env, media) {
  if (!media) throw new Error('No media URL');
  const r = await fetch(media);
  if (!r.ok) throw new Error('Could not download media');
  const blob = await r.blob();
  return transcribeBlob(env, blob, 'video.mp4');
}

async function transcribeBlob(env, blob, name) {
  if (!env.GROQ_API_KEY) throw new Error('GROQ_API_KEY not set');
  if (blob.size > 24 * 1024 * 1024) throw new Error('File over 24 MB');
  const fd = new FormData();
  fd.append('file', blob, name);
  fd.append('model', 'whisper-large-v3-turbo');
  fd.append('response_format', 'json');
  const r = await fetch('https://api.groq.com/openai/v1/audio/transcriptions', {
    method: 'POST', headers: { Authorization: `Bearer ${env.GROQ_API_KEY}` }, body: fd
  });
  if (!r.ok) throw new Error('Transcription failed: ' + (await r.text()).slice(0, 200));
  return { transcript: (await r.json()).text || '' };
}

async function analyze(env, { url, title, description, text, transcript, userNote }) {
  if (!env.GEMINI_API_KEY) throw new Error('GEMINI_API_KEY not set');
  const model = env.GEMINI_MODEL || 'gemini-2.5-flash';
  const source = [
    `URL: ${url}`, title && `Title: ${title}`, description && `Caption/description: ${description}`,
    userNote && `My note: ${userNote}`,
    transcript && `Transcript:\n${transcript.slice(0, 30000)}`,
    text && `Article text:\n${text.slice(0, 20000)}`
  ].filter(Boolean).join('\n\n');
  const prompt = `You file saved content for a yoga ashram video and social media team lead. Content is usually about using AI better, writing scripts, editing video, or video templates for the ashram, or articles worth keeping.
Return JSON with these keys:
- summary: 2 to 3 plain sentences on what this is.
- idea: the one core idea or technique worth remembering, in one sentence.
- about: a short topic label, max 8 words.
- category: exactly one of ${JSON.stringify(CATEGORIES)}.
- tags: 3 to 6 lowercase tags.
- takeaways: up to 5 short, actionable points.
- title: a clean title, max 10 words.
Use simple English and UK spelling. No em dashes. Do not invent facts that are not in the source. If the source is thin, say so in the summary.

${source}`;
  const r = await fetch(`https://generativelanguage.googleapis.com/v1beta/models/${model}:generateContent?key=${env.GEMINI_API_KEY}`, {
    method: 'POST', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ contents: [{ parts: [{ text: prompt }] }], generationConfig: { responseMimeType: 'application/json', temperature: 0.3 } })
  });
  if (!r.ok) throw new Error('Gemini failed: ' + (await r.text()).slice(0, 200));
  const j = await r.json();
  const out = JSON.parse(j.candidates[0].content.parts[0].text);
  if (!CATEGORIES.includes(out.category)) out.category = 'Other';
  return out;
}
