// Activity: the downloads (what needs a hand as large pictures, the rest beside them) and the calendar.
import { limited } from './own.js';
import { arriving, playArriving, STEPS } from './arriving.js';
import { data, reloadLibrary, reloadMatches } from './data.js';
import { focus, preferred, glide } from './nav.js';
import { h, clear, icon, button, label, panel, prose, bar, fit, fitRow, spinner, emptyPage, toast } from './ui.js';
import { sizedImageUrl, formatBytes } from './arr.js';
import { openDetails } from './details.js';
import { Picks, tickMark, selectButton, fillBar, queueActs } from './bulk.js';
import { shell, syncBar, stopPicking, backFromPicking } from './shell.js';
import { setPercent } from './library.js';

// ---------- The count behind Activity in the menu ----------
// What is downloading plus what needs a hand.

const badge = {};            // service -> count
let badgeTimer = 0;

export function startQueueBadge() {
  clearTimeout(badgeTimer);
  const tick = () => {
    const keys = Object.keys(data.clients);
    // The Activity page keeps the count current itself while it's open.
    const work = shell.section === 'activity' || !keys.length ? Promise.resolve()
      : Promise.all(keys.map((k) => data.clients[k].queue().then((q) => setBadge(k, q), () => {})));
    work.then(() => { badgeTimer = setTimeout(tick, 10000); });
  };
  tick();
}

// Libraries follow the queue, like the phone app: when a title joins the queue (grabbed), leaves it (imported) or
// finishes importing, that library reloads, and Jellyfin's matches a little later.
const queueSeen = {}, libraryTimers = {};
let matchesTimer = 0;
function queueChanged(service, entries) {
  const sig = entries.filter((e) => !e.error).map((e) => e.key + (e.phase === 'imported' || e.phase === 'completed' ? '+' : '')).sort().join('|');
  const before = queueSeen[service];
  queueSeen[service] = sig;
  if (before == null || before === sig) return;
  clearTimeout(libraryTimers[service]);
  libraryTimers[service] = setTimeout(() => reloadLibrary(service), 1500);
  clearTimeout(matchesTimer);
  matchesTimer = setTimeout(() => reloadMatches(), 10000);
}

function setBadge(service, entries) {
  queueChanged(service, entries);
  setPercent(service, entries);
  badge[service] = entries.filter((e) => e.attention || e.phase === 'downloading').length;
  drawBadge();
}

export function drawBadge() {
  if (!shell.act) return;
  const n = Object.keys(badge).reduce((a, k) => a + (data.clients[k] ? badge[k] : 0), 0), box = shell.act.querySelector('b');
  box.textContent = n > 99 ? '99+' : n || '';
  box.style.display = n ? '' : 'none';
}

// ---------- Words ----------

/** Radarr and Sonarr send "hh:mm:ss" or "d.hh:mm:ss". */
function timeLeft(t) {
  const m = /^(?:(\d+)\.)?(\d+):(\d+):(\d+)/.exec(t || '');
  if (!m) return '';
  const hrs = (+m[1] || 0) * 24 + (+m[2]), mins = +m[3];
  return (hrs >= 48 ? Math.round(hrs / 24) + ' days' : hrs ? hrs + 'h ' + mins + 'm' : mins ? mins + ' min' : 'Under a minute') + ' left';
}

/** What is wrong with a download, in plain words where the server's own are hard to read. */
function plainReason(e) {
  const said = e.messages.join(' ').toLowerCase(), own = (e.messages[0] || '').trim().replace(/\.$/, '');
  if (e.phase === 'failed' || e.phase === 'failedPending') return own || 'The download failed';
  if (e.phase === 'downloadClientUnavailable') return "The downloader doesn't answer";
  if (/matched|unable to parse|unknown series|unknown movie|was not found in the grabbed release|unexpected/.test(said)) return "Plundarr isn't sure which " + (e.service === 'SONARR' ? 'episode' : 'movie') + ' this is';
  if (/not an upgrade/.test(said)) return 'The copy you have is as good or better';
  if (/sample/.test(said)) return 'It looks like only a sample';
  if (/no files found/.test(said)) return 'There is no video in it';
  if (/stalled/.test(said)) return 'Nobody is sharing it right now';
  return own || e.status;
}

/** "12 min left", "Waiting to start": the one line under a download. */
function queueLine(e) {
  if (e.attention) return plainReason(e);
  if (e.phase === 'downloading') return STEPS[e.step] || timeLeft(e.timeleft) || 'Downloading';
  if (e.phase === 'queued') return 'Waiting to start';
  if (e.phase === 'delayed') { const at = untilText(e); return at ? 'Waiting until ' + at : 'Waiting for a better release'; }
  return e.status;
}

function untilText(e) {
  const d = e.until ? new Date(e.until) : null;
  if (!d || isNaN(d)) return '';
  const time = d.toLocaleTimeString([], { hour: 'numeric', minute: '2-digit' });
  return d.toDateString() === new Date().toDateString() ? time : d.toLocaleDateString([], { weekday: 'short' }) + ' ' + time;
}

const openTitle = (e, id) => data.clients[e.service].title(id).then((it) => openDetails(it), (x) => toast("Couldn't open it: " + x.message));

/** One download: where it stands, what it is, and everything you can do about it. */
function queuePanel(e, reload) {
  const client = data.clients[e.service], state = e.phase === 'delayed' ? 'Waiting' : e.attention ? 'Needs attention' : e.phase === 'queued' ? 'Waiting to start' : e.status;
  const fact = (k, v) => (v ? h('div', { class: 'factrow' }, k, h('span', { text: v })) : null);
  let ready = null;
  panel(e.title, (body, p) => {
    const add = (x) => { if (x) body.appendChild(x); };
    if (e.phase === 'delayed') { const at = untilText(e); add(prose('Waiting for a better release' + (at ? ' until ' + at : '') + '. Your delay rule holds ' + (e.usenet ? 'Usenet downloads' : 'torrents') + ' for a while.')); }
    else if (e.attention) { const why = plainReason(e); add(prose(why + '.')); e.messages.filter((m) => m.trim().replace(/\.$/, '') !== why).slice(0, 4).forEach((m) => add(h('p', { class: 'prose names', text: m }))); }
    else { add(h('div', { class: 'factrow' }, bar(e.progress, 'grow'))); add(h('div', { class: 'factrow strong', text: [Math.floor(e.progress * 100) + '%', e.phase === 'downloading' && !e.step ? timeLeft(e.timeleft) : queueLine(e)].filter(Boolean).join(' · ') })); }
    [fact('Quality', e.quality), fact('Size', e.size ? (e.phase === 'downloading' && e.left > 0 ? formatBytes(e.size - e.left) + ' of ' : '') + formatBytes(e.size) : ''), fact('Downloader', e.client), fact('Found on', e.indexer)].forEach(add);
    const acts = queueActs([e], reload), act = (i, o) => { const a = acts[i]; return a && button(a[1], () => { p.close(); a[2](); }, Object.assign({ icon: a[0] }, o)); };
    const row = (...b) => { b = b.filter(Boolean); if (b.length) add(h('div', { class: 'foot side2' }, b)); };
    const open = e.itemId ? button('Open', () => { p.close(); openTitle(e, e.itemId); }, { icon: e.service === 'RADARR' ? 'film' : 'tv' }) : null;
    const play = ready && button('Play now', () => { p.close(); toast('Starting'); playArriving(client, ready); }, { icon: 'play' });
    if (e.phase === 'delayed') row(act(2), open, act(3));
    else { row(act(0)); row(play, open); row(act(1), act(3)); }
    if (e.release) add(h('p', { class: 'prose names rel', text: e.release }));
    const first = body.querySelector('.btn'); if (first) first.dataset.autofocus = '';
    if (ready !== null || e.phase !== 'downloading' || !data.jf || !e.itemId) return;
    ready = false;
    arriving(client, { service: e.service, id: e.itemId }).then((l) => {
      const code = / S(\d+)E(\d+)$/.exec(e.title);
      ready = l.filter((a) => a.state === 'ready' && (!a.episode || (code && a.episode.season === +code[1] && a.episode.episode === +code[2])))[0] || false;
      if (ready && p.layer.parentNode) p.draw(true);
    }, () => {});
  }, { pic: e.poster || '', sub: (e.service === 'RADARR' ? 'Movie' : 'Show') + ' · ' + state });
}

// ---------- The queue ----------
// Every 3 s while it's open, like the phone app: ask the servers to re-check the download clients, wait for that (well
// under a second), then read the queue. Radarr and Sonarr only update queue progress when they re-check, once a minute on
// their own, so a plain re-read showed the same numbers for up to a minute.
const QUEUE_POLL_MS = 3000;

function renderQueue(v, onCount) {
  const bigs = h('div', { class: 'bigs' }), list = h('div', { class: 'lists' }), inner = h('div', { class: 'actin' }, bigs, list);
  const scroller = h('div', { class: 'actcols', dataset: { marginY: '90' } }, inner), none = h('div');
  v.appendChild(scroller); v.appendChild(none);
  const rows = {}, cards = {}, picks = v._picks = new Picks();
  let now = [], timer = 0, busy = false, first = true;

  const rowFor = (e) => {
    let r = rows[e.key];
    if (!r) {
      r = { title: h('div', { class: 'qname' }), sub: h('div', { class: 'qsub' }), thin: bar(0) };
      r.el = h('div', { class: 'qrow f', tabindex: '-1' }, h('span', { class: 'qpic', style: e.poster ? 'background-image:url("' + e.poster + '")' : null }), h('span', { class: 'qtext' }, r.title, r.sub, r.thin), tickMark(true));
      r.el.addEventListener('click', () => { if (picks.on) { picks.toggle(r.e.key); mark(); } else queuePanel(r.e, () => load(true)); });
      rows[e.key] = r;
    }
    r.e = e;
    if (r.title.textContent !== e.title) { r.title.textContent = e.title; r.fresh = true; }
    r.sub.textContent = queueLine(e);
    r.sub.classList.toggle('hot', e.phase === 'downloading');
    r.thin.style.display = !e.attention && (e.phase === 'downloading' || e.progress > 0) && e.phase !== 'queued' ? '' : 'none';
    r.thin.firstChild.style.width = (e.progress * 100).toFixed(1) + '%';
    return r.el;
  };

  /** A download that needs you: its picture, what is wrong, and what to do. */
  const cardFor = (e) => {
    let c = cards[e.key];
    const lib = e.itemId && ((e.service === 'RADARR' ? data.movies : data.shows) || []).filter((it) => it.id === e.itemId)[0];
    if (!c) {
      c = { h2: h('h2'), p: h('p') };
      const act = (i, o) => button(['Import by hand', 'Block and search', '', 'Remove'][i], () => { const a = queueActs([c.e], () => load(true))[i]; if (a) a[2](); }, o);
      c.about = h('div', { class: 'about f', tabindex: '-1' }, c.h2, c.p);
      c.about.addEventListener('click', () => queuePanel(c.e, () => load(true)));
      c.el = h('div', { class: 'big' }, h('div', { class: 'bigin' }, c.about, limited() ? h('div', { class: 'buttons' }, button('Details', () => queuePanel(c.e, () => load(true)), { icon: 'act', autofocus: true })) : h('div', { class: 'buttons' }, e.canImport ? act(0, { icon: 'down', w: 348, autofocus: true }) : null, act(1, { icon: 'block', w: 340 }), act(3))));
      cards[e.key] = c;
    }
    c.e = e;
    const pic = lib && lib.fanart ? sizedImageUrl(lib.fanart, 780) : e.poster;
    if (pic && c.pic !== pic) { c.pic = pic; c.el.style.backgroundImage = 'url("' + pic + '")'; }
    if (c.h2.textContent !== e.title) { c.h2.textContent = e.title; c.fresh = true; }
    const why = plainReason(e);
    c.p.textContent = e.canImport && /^Plundarr isn't sure/.test(why) ? 'Downloaded, but ' + why : why;
    return c.el;
  };

  const mark = () => { Object.keys(rows).forEach((k) => rows[k].el.classList.toggle('picked', picks.has(k))); syncBar(); };
  v._redraw = () => { render(now); focus(preferred(scroller)); };
  v._select = () => { picks.on = true; syncBar(); render(now); focus(list.querySelector('.qrow') || preferred(shell.selbar)); };
  v._back = () => backFromPicking(v);
  v._fillBar = (box) => {
    const items = now.filter((e) => !e.error && picks.has(e.key));
    fillBar(box, items.length, queueActs(items, () => { if (picks.on) stopPicking(v); load(true); }), {
      done: () => stopPicking(v), all: () => { picks.set(now.filter((e) => !e.error).map((e) => e.key)); mark(); }, none: () => { picks.set([]); mark(); },
    });
  };

  /** Puts [els] into [box] in this order without rebuilding them, so bars slide and the remote stays where it is. */
  const order = (box, els) => {
    els.forEach((el, i) => { if (box.children[i] !== el) box.insertBefore(el, box.children[i] || null); });
    while (box.children.length > els.length) box.removeChild(box.lastChild);
  };
  const heads = {};
  const head = (text) => (heads[text] = heads[text] || h('h3', { class: 'sec', text }));

  let shown = false;   // the first time something is there, the remote goes to it from the word Queue
  const render = (entries) => {
    now = entries;
    const had = document.activeElement, mine = scroller.contains(had), at = mine ? Array.prototype.indexOf.call(scroller.querySelectorAll('.f'), had) : -1;
    const bad = entries.filter((e) => e.error), good = entries.filter((e) => !e.error);
    const hand = picks.on ? [] : good.filter((e) => e.attention), rest = picks.on ? good : good.filter((e) => !e.attention);
    const keep = {};
    good.forEach((e) => { keep[e.key] = true; });
    [rows, cards].forEach((m) => Object.keys(m).forEach((k) => { if (!keep[k]) delete m[k]; }));
    if (picks.on) { picks.set(good.filter((e) => picks.has(e.key)).map((e) => e.key)); if (!good.length) { stopPicking(v); return; } }
    order(bigs, hand.map(cardFor));
    const going = rest.filter((e) => e.phase === 'downloading'), wait = rest.filter((e) => e.phase !== 'downloading');
    const errors = bad.map((e) => h('p', { class: 'prose', text: (e.service === 'RADARR' ? "Can't reach Radarr: " : "Can't reach Sonarr: ") + e.error }));
    order(list, errors.concat(picks.on ? good.map(rowFor) : [].concat(going.length ? head('Downloading') : [], going.map(rowFor), wait.length ? head('In queue') : [], wait.map(rowFor))));
    bigs.style.display = hand.length ? '' : 'none';
    list.classList.toggle('alone', !hand.length);
    const empty = !good.length && !bad.length;
    if (!shown && !empty) { shown = true; setTimeout(() => { const a = document.activeElement; if (a && a.classList.contains('tab') && a.classList.contains('on')) focus(preferred(scroller)); }, 0); }
    clear(none);
    if (empty) none.appendChild(emptyPage('down', 'Nothing is downloading', 'What you add or search for shows up here while it comes in.'));
    [rows, cards].forEach((m) => Object.keys(m).forEach((k) => { if (m[k].fresh && scroller.offsetParent) { m[k].fresh = false; fit(m[k].title || m[k].h2, 0.62); const b = m[k].el.querySelector('.bigin .buttons'); if (b) fitRow(b); } }));
    onCount(good.length);
    if (mine && document.activeElement !== had) { const f = scroller.querySelectorAll('.f'); if (scroller.contains(had)) focus(had); else focus(f[Math.min(at, f.length - 1)] || preferred(v)); }
    if (picks.on) mark();
  };

  const load = (nudge) => {
    clearTimeout(timer);
    if (shell.section !== 'activity' && !first) return Promise.resolve();
    const keys = Object.keys(data.clients), started = Date.now();
    if (first && !none.firstChild) none.appendChild(h('div', { class: 'blank' }, spinner()));
    const fresh = nudge ? Promise.all(keys.map((k) => data.clients[k].refreshDownloadsAndWait().catch(() => {}))) : Promise.resolve();
    return fresh.then(() => Promise.all(keys.map((k) => data.clients[k].queue().catch((e) => [{ error: e.message, service: k }])))).then((parts) => {
      parts.forEach((p, i) => { if (!(p[0] && p[0].error)) setBadge(keys[i], p); });
      const all = [].concat.apply([], parts), was = first;
      first = false;
      all.sort((a, b) => (b.serious ? 2 : b.attention ? 1 : 0) - (a.serious ? 2 : a.attention ? 1 : 0));
      render(all);
      if (was && v._landed) v._landed();
    }).then(() => { if (shell.section === 'activity') timer = setTimeout(() => load(true), Math.max(1000, QUEUE_POLL_MS - (Date.now() - started))); });
  };
  const again = () => {
    if (busy) return;
    busy = true; clearTimeout(timer);
    toast('Checking the downloads');
    load(true).then(() => { busy = false; }, () => { busy = false; });
  };
  const top = () => { glide(scroller, 'scrollTop', 0); };
  return { load, again, scroller, none, top, count: () => now.filter((e) => !e.error).length };
}

// ---------- The calendar ----------

const DAY = 864e5;

/** Two weeks at a time from today; Earlier and Later move it a week. */
function renderCalendar(v, range) {
  const list = h('div', { class: 'cals' }), scroller = h('div', { class: 'actcols', dataset: { marginY: '60' } }, list), none = h('div');
  v.appendChild(scroller); v.appendChild(none);
  let weeks = 0, seq = 0, drawn = '';
  const load = () => {
    const my = ++seq, bad = [];
    const start = new Date(); start.setHours(0, 0, 0, 0); start.setDate(start.getDate() + weeks * 7);
    const end = new Date(start.getTime() + 14 * DAY), day = (d) => d.getDate() + ' ' + d.toLocaleDateString([], { month: 'short' });
    range.textContent = day(start) + ' to ' + day(new Date(end.getTime() - DAY / 2));
    if (!list.children.length) { clear(none); none.appendChild(h('div', { class: 'blank' }, spinner())); }
    Promise.all(Object.keys(data.clients).map((k) => data.clients[k].calendar(start, end).catch((e) => { bad.push("Can't reach " + (k === 'RADARR' ? 'Radarr' : 'Sonarr') + ': ' + e.message); return []; }))).then((parts) => {
      if (my !== seq) return;
      const all = [].concat.apply([], parts).sort((a, b) => a.date - b.date), sig = JSON.stringify([weeks, all, bad]);
      if (sig === drawn) return;
      drawn = sig;
      const at = Array.prototype.indexOf.call(list.children, document.activeElement);
      clear(list); clear(none);
      if (!all.length) none.appendChild(emptyPage('act', bad.length ? "Can't show the calendar" : 'Nothing in these two weeks', bad.length ? bad.join('. ') : 'Shows and movies you follow appear here when they come out.'));
      const today = new Date().toDateString();
      all.forEach((e) => {
        // Release dates have no time and come as midnight UTC, so they are read in UTC.
        const zone = e.timed ? {} : { timeZone: 'UTC' }, say = (o) => e.date.toLocaleDateString([], Object.assign({}, o, zone));
        const lib = ((e.service === 'RADARR' ? data.movies : data.shows) || []).filter((it) => it.id === e.titleId)[0];
        const pic = lib && (lib.fanart ? sizedImageUrl(lib.fanart, 500) : lib.poster);
        const time = e.hasFile ? 'On disk' : e.timed ? e.date.toLocaleTimeString([], { hour: 'numeric', minute: '2-digit' }) : '';
        const c = h('div', { class: 'calcard f', tabindex: '-1' }, h('div', { class: 'caltext' },
          h('div', { class: 'calday' }, h('b', { text: say({ day: 'numeric' }).replace(/\D/g, '') }), e.timed && e.date.toDateString() === today ? 'Today' : say({ weekday: 'long' })),
          h('div', { class: 'calname', text: e.title }), h('div', { class: 'calsub', text: [e.detail, time].filter(Boolean).join(' · ') })),
        h('div', { class: 'calpic', style: pic ? 'background-image:url("' + pic + '")' : null }));
        c.addEventListener('click', () => { if (e.titleId) openTitle(e, e.titleId); });
        list.appendChild(c);
        fit(c.querySelector('.calname'), 0.72); fit(c.querySelector('.calsub'), 0.72);
      });
      if (at >= 0) focus(list.children[Math.min(at, list.children.length - 1)] || preferred(v));
      if (v._landed) v._landed();
    });
  };
  return { load, scroller, none, move: (d) => { weeks += d; load(); } };
}

// ---------- The page ----------

export function renderActivity(v) {
  let tab = 'queue', count = 0;
  const range = h('span', { class: 'range' }), bar = h('div', { class: 'tabrow' });
  const tabOf = (id, text) => { const t = h('div', { class: 'tab f', tabindex: '-1', dataset: { k: id } }, label(text)); t.addEventListener('click', () => { tab = id; sync(); if (id === 'calendar') cal.load(); }); return t; };
  const queueTab = tabOf('queue', 'Queue'), calTab = tabOf('calendar', 'Calendar');
  const earlier = button('Earlier', () => cal.move(-1), { icon: 'back', small: true }), later = button('Later', () => cal.move(1), { after: 'chev', small: true });
  const again = button('Refresh', () => q.again(), { icon: 'restart', small: true }), pick = selectButton(() => v._select());
  v.appendChild(bar);
  const grow = h('div', { class: 'grow' });
  [queueTab, calTab, grow, earlier, range, later, again, pick].forEach((x) => bar.appendChild(x));
  const sync = () => {
    const onQ = tab === 'queue', show = (el, on) => { el.style.display = on ? '' : 'none'; };
    const l = queueTab.querySelector('.label'), text = count ? 'Queue ' + count : 'Queue';
    if (l.textContent !== text) { l.textContent = text; l.dataset.t = text; }
    queueTab.classList.toggle('on', onQ); calTab.classList.toggle('on', !onQ);
    [again].forEach((x) => show(x, onQ)); show(pick, onQ && count > 0);
    [earlier, range, later].forEach((x) => show(x, !onQ));
    [q.scroller, q.none].forEach((x) => show(x, onQ)); [cal.scroller, cal.none].forEach((x) => show(x, !onQ));
  };
  const q = renderQueue(v, (n) => { if (n !== count) { count = n; if (!n && document.activeElement === pick) focus(again); sync(); } });
  const cal = renderCalendar(v, range);
  // The page is there before what is in it: the remote goes to the first thing once it is.
  let landing = false;
  v._landed = () => { if (landing && shell.section === 'activity' && document.activeElement && bar.contains(document.activeElement)) { landing = false; const f = v._enter(); if (f) focus(f); } };
  v._enter = () => (tab === 'queue' ? q.scroller.querySelector('.big .btn, .qrow.f') : cal.scroller.querySelector('.f')) || (tab === 'queue' ? queueTab : calTab);
  v._refresh = () => { q.load(true); if (tab === 'calendar') cal.load(); };
  sync();
  q.load(true);
}
