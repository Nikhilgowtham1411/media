(function () {
  if (window.ML) return;
  const N = window.Native;
  const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
  const CH = 2 * 1024 * 1024;

  function b64(buf) {
    const u = new Uint8Array(buf);
    let s = '';
    const k = 0x8000;
    for (let i = 0; i < u.length; i += k) s += String.fromCharCode.apply(null, u.subarray(i, i + k));
    return btoa(s);
  }

  function thumbOf(el) {
    try {
      const w = el.videoWidth || el.naturalWidth || el.width || el.clientWidth || 0;
      const h = el.videoHeight || el.naturalHeight || el.height || el.clientHeight || 0;
      if (!w || !h) return '';
      const k = Math.min(1, 240 / w);
      const c = document.createElement('canvas');
      c.width = Math.max(1, Math.round(w * k));
      c.height = Math.max(1, Math.round(h * k));
      c.getContext('2d').drawImage(el, 0, 0, c.width, c.height);
      return c.toDataURL('image/jpeg', 0.6);
    } catch (e) { return ''; }
  }

  function units() {
    const out = [];
    document.querySelectorAll('.bubble[data-mid]').forEach((b) => {
      const al = b.querySelectorAll('.album-item[data-mid]');
      if (al.length) al.forEach((a) => out.push({ mid: a.dataset.mid, el: a }));
      else out.push({ mid: b.dataset.mid, el: b });
    });
    return out;
  }

  function kindOf(el) {
    if (el.querySelector('.video-time, .video-play, video, .media-video, .media-round')) return 'video';
    if (el.querySelector('.media-photo')) return 'photo';
    return null;
  }

  function detect() {
    const res = [];
    const seen = {};
    units().forEach((u) => {
      if (seen[u.mid]) return;
      const kind = kindOf(u.el);
      if (!kind) return;
      seen[u.mid] = 1;
      const img = u.el.querySelector('canvas.media-photo, img.media-photo, canvas.thumbnail, img.thumbnail, video, .media-container img, .media-container canvas');
      const dur = (u.el.querySelector('.video-time') || {}).textContent || '';
      res.push({ id: String(u.mid), type: kind, thumb: img ? thumbOf(img) : '', label: (kind === 'video' ? 'Video ' : 'Photo ') + dur.trim() });
    });
    N.items(JSON.stringify(res));
  }

  async function loadOlder() {
    const sc = document.querySelector('.bubbles .scrollable') || document.querySelector('.bubbles');
    if (!sc) { N.status('Chat open చేయండి'); return; }
    for (let i = 0; i < 4; i++) { sc.scrollTop = 0; await sleep(900); }
    detect();
  }

  function viewerSrc(kind) {
    const root = document.querySelector('.media-viewer-whole') || document;
    if (kind === 'video') {
      const v = root.querySelector('video');
      if (v && (v.currentSrc || v.src)) return v.currentSrc || v.src;
      return null;
    }
    const imgs = Array.from(root.querySelectorAll('img')).filter((i) => i.src && i.naturalWidth > 300);
    imgs.sort((a, b) => b.naturalWidth - a.naturalWidth);
    return imgs[0] ? imgs[0].src : null;
  }

  function closeViewer() {
    const x = document.querySelector('.media-viewer-whole .tgico-close, .media-viewer-whole [class*="close"]');
    if (x) x.click();
    else document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', keyCode: 27, bubbles: true }));
  }

  async function sendBlob(id, b, kind) {
    N.begin(id, b.type || (kind === 'photo' ? 'image/jpeg' : 'video/mp4'));
    for (let p = 0; p < b.size; p += CH) {
      N.chunk(id, b64(await b.slice(p, p + CH).arrayBuffer()));
      N.progress(id, Math.round((Math.min(p + CH, b.size) * 100) / b.size));
    }
    N.end(id);
  }

  async function pull(src, id, kind) {
    if (src.startsWith('blob:')) { await sendBlob(id, await (await fetch(src)).blob(), kind); return; }
    let start = 0, total = Infinity, began = false;
    while (start < total) {
      const r = await fetch(src, { headers: { Range: 'bytes=' + start + '-' + (start + CH - 1) } });
      if (r.status === 200) { await sendBlob(id, await r.blob(), kind); return; }
      if (r.status !== 206) throw new Error('http ' + r.status);
      const m = (r.headers.get('Content-Range') || '').match(/\/(\d+)$/);
      if (m) total = parseInt(m[1], 10);
      const buf = await r.arrayBuffer();
      if (!buf.byteLength) break;
      if (!began) { N.begin(id, r.headers.get('Content-Type') || (kind === 'photo' ? 'image/jpeg' : 'video/mp4')); began = true; }
      N.chunk(id, b64(buf));
      start += buf.byteLength;
      if (total < Infinity) N.progress(id, Math.round((start * 100) / total));
    }
    if (!began) throw new Error('empty');
    N.end(id);
  }

  async function one(id, kind) {
    const u = units().find((x) => String(x.mid) === String(id));
    if (!u) throw new Error('message not loaded');
    const target = u.el.querySelector('.media-photo, .media-video, .media-container, .attachment') || u.el;
    target.scrollIntoView({ block: 'center' });
    await sleep(300);
    target.dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true, view: window }));
    let src = null, last = null, stable = 0;
    for (let i = 0; i < 40; i++) {
      await sleep(400);
      src = viewerSrc(kind);
      if (src) {
        if (kind === 'video') break;
        if (src === last) { if (++stable >= 2) break; } else { stable = 0; last = src; }
      }
    }
    if (!src) { closeViewer(); throw new Error('no media (protected?)'); }
    try { await pull(src, id, kind); } finally { closeViewer(); await sleep(500); }
  }

  async function download(list) {
    for (const it of list) {
      try { await one(it.id, it.type); N.done(it.id, true, ''); }
      catch (e) { N.abort(it.id); N.done(it.id, false, String(e && e.message ? e.message : e)); closeViewer(); await sleep(600); }
    }
  }

  window.ML = { detect, loadOlder, download };
})();
