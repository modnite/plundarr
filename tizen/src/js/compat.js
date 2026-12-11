// Older Samsung TVs (Chromium 56 to 66) have no BigInt. The AES-GCM code only uses it to write two small
// lengths into a DataView, so plain numbers are enough there.
if (typeof window.BigInt === 'undefined') {
  window.BigInt = function (n) { return Number(n); };
}
if (!DataView.prototype.setBigUint64) {
  DataView.prototype.setBigUint64 = function (offset, value, littleEndian) {
    const v = Number(value);
    const hi = Math.floor(v / 4294967296) >>> 0, lo = v >>> 0;
    if (littleEndian) { this.setUint32(offset, lo, true); this.setUint32(offset + 4, hi, true); }
    else { this.setUint32(offset, hi, false); this.setUint32(offset + 4, lo, false); }
  };
}
if (!Element.prototype.closest) {
  Element.prototype.closest = function (sel) {
    let el = this;
    while (el && el.nodeType === 1) { if (el.matches ? el.matches(sel) : el.webkitMatchesSelector(sel)) return el; el = el.parentElement; }
    return null;
  };
}

// Before Chromium 94 an outline is always a rectangle, even around a pill or rounded box. Those TVs
// (Tizen 6.5 and older) get the focus ring as a box-shadow instead, which follows the rounded corners.
(function () {
  const m = /Chrome\/(\d+)/.exec(navigator.userAgent);
  if (m && Number(m[1]) < 94) document.documentElement.className += ' squareoutline';
})();
