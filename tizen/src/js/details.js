// Full-screen title page: facts, Play/Resume through Jellyfin, episodes, add, search and monitoring.
import { data, jfFor, reloadLibrary, reloadMatches } from './data.js';
import { focus, preferred } from './nav.js';
import { h, clear, button, setLabel, spinner, dialog, toast, clock, runtimeText } from './ui.js';
import { playJellyfin } from './player.js';
import { lowQuality } from './arr.js';

/** Opens a page over everything else. Back (or close()) removes it and puts focus back. */
export function page(cls, build) {
  const before = document.activeElement;
  const el = h('div', { class: 'page scope ' + (cls || '') });
  const close = () => {
    el.remove();
    if (el._onClose) el._onClose();
    if (before && document.body.contains(before)) focus(before);
  };
  el._back = close;
  build(el, close);
  document.body.appendChild(el);
  setTimeout(() => focus(preferred(el)), 0);
  return el;
}

export function openDetails(item, opts) {
  opts = opts || {};
  const client = data.clients[item.service];
  page('details', (el, close) => {
    // Flat page (no backdrop): the poster carries the colour.
    const body = h('div', { class: 'dbody' });
    const scroller = h('div', { class: 'dscroll', dataset: { marginY: '160' } }, body);
    el.appendChild(scroller);

    const draw = (cur) => {
      item = cur;
      clear(body);
      const jf = jfFor(item);
      // Same layout as the Android TV details page: poster beside the facts, the status line and the buttons.
      const facts = h('div', { class: 'dfacts' });
      body.appendChild(h('div', { class: 'dtop' }, detailPoster(item), facts));
      facts.appendChild(h('h1', { class: 'title', text: item.title }));
      facts.appendChild(h('div', { class: 'meta soft', text: [item.year, item.runtime ? runtimeText(item.runtime) : null, item.certification, item.network].filter(Boolean).join(' · ') }));
      facts.appendChild(statusLine(item));
      if (item.genres && item.genres.length) facts.appendChild(h('div', { class: 'genres soft', text: item.genres.slice(0, 4).join(' · ') }));
      facts.appendChild(h('p', { class: 'overview clamp3', text: item.overview || 'No summary available.' }));

      const btns = h('div', { class: 'buttons' });
      facts.appendChild(btns);
      let first = null;
      if (jf && (jf.isPlayable || jf.isSeries)) {
        if (jf.isPlayable) {
          first = button(jf.canResume ? 'Resume ' + clock(jf.positionTicks) : jf.played ? 'Play again' : 'Play', () => playJellyfin(jf, jf.canResume), { kind: 'primary', icon: 'play' });
          btns.appendChild(first);
          if (jf.canResume) btns.appendChild(button('Restart', () => playJellyfin(jf, false), { icon: 'replay' }));
          // Time left reads better from the sofa than a loose progress line between the buttons.
          if (jf.canResume && jf.runTimeTicks) {
            const leftMin = Math.max(0, Math.floor((jf.runTimeTicks - jf.positionTicks) / 6e8));
            btns.appendChild(h('span', { class: 'soft timeleft', text: leftMin >= 60 ? Math.floor(leftMin / 60) + ' h ' + (leftMin % 60) + ' min left' : leftMin + ' min left' }));
          }
        } else {
          first = button('Play', () => playItem(item, jf, true), { kind: 'primary', icon: 'play' });
          btns.appendChild(first);
          data.jf.nextUp(jf.id).then((ep) => {
            if (ep && document.body.contains(first)) setLabel(first, (ep.canResume ? 'Resume ' : 'Play ') + ep.label);
          }, () => null);
        }
      }
      if (!item.inLibrary) {
        if (client) {
          first = first || button('Add', () => addFlow(client, item, (added) => { if (opts.onAdded) opts.onAdded(); draw(added); }), { kind: 'primary', icon: 'add' });
          btns.appendChild(first);
        }
      } else if (client) {
        // A cam or telesync copy: swap it for a proper release (the quality chip says which).
        if (item.service === 'RADARR' && lowQuality(item)) {
          let busy = false;
          btns.appendChild(button('Upgrade', (b) => {
            if (busy) return;
            busy = true; setLabel(b, 'Searching…');
            client.upgrade(item).then((r) => {
              toast(r.result === 'grabbed' ? item.title + ': downloading ' + r.quality + '. It replaces the old copy when done.'
                : r.result === 'busy' ? item.title + ': already downloading.' : item.title + ': no better release yet.');
            }, (e) => toast("Couldn't search for an upgrade: " + e.message)).then(() => { busy = false; setLabel(b, 'Upgrade'); });
          }, { icon: 'upgrade' }));
        }
        btns.appendChild(button('Search', (b) => {
          client.searchNow(item).then(() => toast((item.service === 'RADARR' ? 'Searching for ' : 'Searching for missing episodes of ') + item.title), (e) => toast(e.message));
        }, { icon: 'search' }));
        btns.appendChild(button(item.monitored ? 'Monitored' : 'Monitor', (b) => {
          client.setMonitored(item, !item.monitored).then((updated) => {
            toast(updated.monitored ? 'Monitoring ' + item.title : 'Stopped monitoring ' + item.title);
            reloadLibrary(item.service);
            draw(updated);
            focus(body.querySelector('.buttons .btn:last-of-type') || body.querySelector('.buttons').lastChild);
          }, (e) => toast(e.message));
        }, { icon: item.monitored ? 'bookmark' : 'bookmarkOff' }));
      }
      if (first) first.dataset.autofocus = '';

      if (jf && jf.isSeries) body.appendChild(episodes(jf));
      else if (item.inLibrary && !jf && data.jf && !item.missing) body.appendChild(h('p', { class: 'soft small', text: "Jellyfin doesn't have this yet, so it can't be played here." }));
    };
    draw(item);
  });
}

/** Plays a library title: the movie, or for a show the next episode to watch. */
export function playItem(item, jf, resume) {
  if (!jf) return;
  if (jf.isPlayable) { playJellyfin(jf, resume && jf.canResume); return; }
  data.jf.nextUp(jf.id).then((ep) => {
    if (ep) playJellyfin(ep, ep.canResume);
    else return data.jf.episodes(jf.id).then((list) => { if (list[0]) playJellyfin(list[0], false); else toast('No episodes to play.'); });
  }, (e) => toast(e.message));
}

/** Season tabs and a row of episode cards with pictures, like the Android TV app. */
function episodes(series) {
  const wrap = h('div', { class: 'episodes' });
  const seasonsRow = h('div', { class: 'chips seasons', dataset: { group: 'row' } });
  const list = h('div', { class: 'row eprowlist', dataset: { marginX: '96' } });
  wrap.appendChild(h('div', { class: 'shelf', dataset: { row: 'seasons' } }, seasonsRow));
  wrap.appendChild(h('div', { class: 'shelf', dataset: { row: 'episodes' } }, list));
  seasonsRow.appendChild(spinner());
  let shown = null;
  const showSeason = (s) => {
    if (shown === s) return;
    shown = s;
    Array.prototype.forEach.call(seasonsRow.children, (b) => b.classList.toggle('on', b._season === s));
    clear(list).appendChild(h('div', { class: 'soft', text: 'Loading episodes…' }));
    list._gscrollLeft = null; list.scrollLeft = 0;
    data.jf.episodes(series.id, s.id).then((eps) => {
      if (shown !== s) return;
      clear(list);
      eps.forEach((ep) => list.appendChild(episodeCard(ep)));
      if (!eps.length) list.appendChild(h('div', { class: 'soft', text: 'No episodes in Jellyfin for this season.' }));
    }, (e) => { clear(list).appendChild(h('div', { class: 'soft', text: "Couldn't load episodes: " + e.message })); });
  };
  data.jf.seasons(series.id).then((seasons) => {
    clear(seasonsRow);
    seasons.forEach((s) => {
      const b = button(s.name, () => showSeason(s), { cls: 'chip' });
      b._season = s;
      // Like Android: moving along the tabs opens each season.
      b.addEventListener('focus', () => showSeason(s));
      seasonsRow.appendChild(b);
    });
    // Start on the season of the next episode to watch.
    data.jf.nextUp(series.id).then((ep) => ep, () => null).then((ep) => {
      const s = (ep && seasons.find((x) => x.id === ep.seasonId)) || seasons.find((x) => !x.played) || seasons[0];
      if (s) showSeason(s);
    });
  }, (e) => { clear(seasonsRow).appendChild(h('div', { class: 'soft', text: e.message })); });
  return wrap;
}

function episodeCard(ep) {
  const label = [ep.label, ep.played ? 'watched ✓' : ep.canResume ? clock(ep.positionTicks) + ' in' : null].filter(Boolean).join(' · ');
  const box = h('div', { class: 'epthumb f', tabindex: '-1' });
  if (ep.hasPrimary) {
    const img = h('img', { alt: '', decoding: 'async' });
    img.onerror = () => { img.remove(); box.appendChild(h('div', { class: 'eplabel', text: ep.label })); };
    img.src = data.jf.imageUrl(ep.id, 240);
    box.appendChild(img);
  } else {
    box.appendChild(h('div', { class: 'eplabel', text: ep.label }));
  }
  if (ep.progress && !ep.played) box.appendChild(h('div', { class: 'epbar', style: 'width:' + Math.round(ep.progress * 100) + '%' }));
  box.addEventListener('click', () => playJellyfin(ep, ep.canResume));
  return h('div', { class: 'epcard' }, box, h('div', { class: 'eplab soft', text: label }), h('div', { class: 'epname', text: ep.name }));
}

function detailPoster(item) {
  const box = h('div', { class: 'dposter' });
  if (item.poster) {
    const img = h('img', { alt: '', src: item.poster, decoding: 'async' });
    img.onerror = () => { img.remove(); box.appendChild(h('div', { class: 'ptitle', text: item.title })); };
    box.appendChild(img);
  } else box.appendChild(h('div', { class: 'ptitle', text: item.title }));
  return box;
}

/** Downloaded / Missing / Unmonitored, quality and rating, as small coloured chips (Android's StatusChip). */
/** A dot in the status colour, then status · quality · rating, as on Android TV. */
function statusLine(item) {
  const parts = [];
  let tone = 'idle';
  if (item.inLibrary) {
    if (item.service === 'RADARR' && !item.missing) { parts.push('Downloaded'); tone = 'good'; }
    else if (item.service === 'RADARR' && item.monitored) { parts.push('Missing'); tone = 'bad'; }
    else if (item.service === 'SONARR' && item.status) { parts.push(item.status.split(' ·')[0]); tone = item.missing ? 'warn' : 'good'; }
  } else parts.push('Not in your library');
  const q = item.raw && item.raw.movieFile && item.raw.movieFile.quality && item.raw.movieFile.quality.quality;
  if (q && q.name) parts.push(q.name);
  if (item.rating) parts.push('★ ' + item.rating.toFixed(1));
  if (item.inLibrary && !item.monitored) parts.push('Unmonitored');
  return h('div', { class: 'sline' }, h('span', { class: 'sdot ' + tone }), h('span', { text: parts.join(' · ') }));
}

function addFlow(client, item, onAdded) {
  dialog('Add ' + item.title, (close) => {
    const body = h('div', null, spinner());
    Promise.all([client.qualityProfiles(), client.rootFolders()]).then((r) => {
      const profiles = r[0], folders = r[1];
      clear(body);
      if (!profiles.length || !folders.length) {
        body.appendChild(h('p', { class: 'soft', text: 'Set up a quality profile and a root folder in ' + (client.service === 'RADARR' ? 'Radarr' : 'Sonarr') + ' first.' }));
        body.appendChild(h('div', { class: 'actions' }, button('Close', close, { autofocus: true })));
        return;
      }
      let profile = profiles[0], folder = folders[0];
      const pBtn = button('Quality: ' + profile.name, () => {
        profile = profiles[(profiles.indexOf(profile) + 1) % profiles.length];
        setLabel(pBtn, 'Quality: ' + profile.name);
      }, { cls: 'wide' });
      const fBtn = button('Folder: ' + folder.path, () => {
        folder = folders[(folders.indexOf(folder) + 1) % folders.length];
        setLabel(fBtn, 'Folder: ' + folder.path);
      }, { cls: 'wide' });
      body.appendChild(h('p', { class: 'soft small', text: 'Press OK on a setting to change it.' }));
      body.appendChild(h('div', { class: 'stack' }, pBtn, folders.length > 1 ? fBtn : h('div', { class: 'soft', text: 'Folder: ' + folder.path })));
      const go = (searchNow) => {
        clear(body).appendChild(spinner());
        client.add(item, { qualityProfileId: profile.id, rootFolderPath: folder.path, searchNow }).then((added) => {
          close();
          toast('Added ' + item.title + (searchNow ? ' and started searching' : ''));
          reloadLibrary(item.service).then(() => reloadMatches());
          onAdded(added);
        }, (e) => { close(); toast("Couldn't add it: " + e.message); });
      };
      body.appendChild(h('div', { class: 'actions' },
        button('Add and search', () => go(true), { kind: 'primary', autofocus: true }),
        button('Just add', () => go(false)),
        button('Cancel', close)));
      focus(preferred(body.closest('.scope')));
    }, (e) => { clear(body).appendChild(h('p', { class: 'soft', text: e.message })); });
    return body;
  });
}
