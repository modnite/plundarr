// Another site sends people back here after they sign in. Hands the answer to the settings page and closes.
const p = {}; new URLSearchParams(location.search).forEach((v, k) => { p[k] = v; });
new BroadcastChannel('plundarr-signin').postMessage(p);
setTimeout(() => window.close(), 300);
