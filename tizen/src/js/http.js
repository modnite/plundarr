// XMLHttpRequest rather than fetch: it has a timeout on every Tizen version (fetch has no abort before Chromium 66).

export class HttpError extends Error {
  constructor(status, message, body) {
    super(message);
    this.status = status;
    this.body = body || '';
  }
}

export function request(method, url, opts) {
  opts = opts || {};
  return new Promise((resolve, reject) => {
    const x = new XMLHttpRequest();
    x.open(method, url, true);
    x.timeout = opts.timeout || 20000;
    if (opts.binary) x.responseType = 'arraybuffer';
    const headers = opts.headers || {};
    Object.keys(headers).forEach((k) => x.setRequestHeader(k, headers[k]));
    x.onload = () => resolve(opts.binary ? { status: x.status, bytes: x.response, range: x.getResponseHeader('Content-Range') } : { status: x.status, text: x.responseText || '' });
    x.onerror = () => reject(new HttpError(0, "Couldn't reach the server."));
    x.ontimeout = () => reject(new HttpError(0, 'The server took too long to answer.'));
    x.send(opts.body == null ? null : opts.body);
  });
}

/** JSON call that throws HttpError with a readable message on failure. */
const own = (text) => { try { return JSON.parse(text).error || ''; } catch (e) { return ''; } };

export async function json(method, url, opts) {
  opts = opts || {};
  const headers = Object.assign({ Accept: 'application/json' }, opts.headers || {});
  let body = null;
  if (opts.json !== undefined) {
    headers['Content-Type'] = 'application/json';
    body = JSON.stringify(opts.json);
  }
  const res = await request(method, url, { headers, body, timeout: opts.timeout });
  if (res.status < 200 || res.status >= 300) {
    let msg;
    if (res.status === 403 && / already watching as /.test(res.text || '') && res.text.length < 200) msg = res.text;
    // Plundarr Server says in words what an account can't do.
    else if ((res.status === 403 || res.status === 429) && own(res.text)) msg = own(res.text);
    else if (res.status === 401) msg = 'The key or sign-in was rejected (401).';
    else if (res.status === 404) msg = 'Not found (404). Check the address, port and URL base.';
    else msg = 'Server answered ' + res.status + '.';
    throw new HttpError(res.status, msg, res.text);
  }
  if (!res.text) return null;
  try { return JSON.parse(res.text); } catch (e) { return res.text; }
}

export function query(params) {
  const parts = [];
  Object.keys(params || {}).forEach((k) => {
    const v = params[k];
    if (v === undefined || v === null) return;
    parts.push(encodeURIComponent(k) + '=' + encodeURIComponent(String(v)));
  });
  return parts.length ? '?' + parts.join('&') : '';
}
