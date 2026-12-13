# Claude Save

Share a reel or article from your Pixel 7. It saves the link, transcribes the audio, writes the summary and core idea, and files it under a category.

## How it works
1. `index.html` is an installable web app (PWA). Once installed, Android lists "Claude Save" in the Share sheet.
2. The share lands in the app. It stores the item on your phone (IndexedDB) straight away, so nothing is lost if you are offline.
3. The app calls `worker/worker.js`, a free Cloudflare Worker that holds your keys:
   - `/extract` reads the page's title, caption and article text.
   - `/transcribe-url` and `/transcribe-file` send audio to Groq Whisper (free).
   - `/analyze` asks Gemini (free tier) for summary, idea, about, category, tags and takeaways.

## Set up (all free)
1. Keys: get a Gemini key at aistudio.google.com and a Groq key at console.groq.com.
2. Backend: `npm i -g wrangler && wrangler deploy`, then
   `wrangler secret put GEMINI_API_KEY`, `GROQ_API_KEY`, `APP_TOKEN` (any long random string).
3. App: deploy this folder to Cloudflare Pages (it must sit at the site root, because the share target is `/share`).
4. On the Pixel: open the Pages URL in Chrome, menu, Install app. Open it, Settings, paste the Worker URL and token.
5. Share a reel from Instagram, choose Claude Save.

## Known limits
- Instagram blocks most automated video downloads. For public reels the Worker tries the link; if it cannot get the video you still get the caption, summary and category. To force a full transcript, screen-record or download the reel and share that video file to Claude Save (up to 24 MB).
- Categories are set in `CATEGORIES` in `worker/worker.js`. Edit them to suit.
- Local test: `python3 -m http.server 8080` in this folder.
