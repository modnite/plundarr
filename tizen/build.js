// Builds the TV app into build/www (what goes in the .wgt).
const esbuild = require('esbuild');
const fs = require('fs');
const path = require('path');

const out = path.join(__dirname, 'build', 'www');
fs.rmSync(out, { recursive: true, force: true });
fs.mkdirSync(out, { recursive: true });

esbuild.buildSync({
  entryPoints: [path.join(__dirname, 'src/js/main.js')],
  bundle: true,
  format: 'iife',
  // Samsung TVs from 2018 (Tizen 4.0) run Chromium 56.
  target: ['chrome56'],
  minify: process.argv.includes('--min'),
  sourcemap: false,
  outfile: path.join(out, 'app.js'),
  define: { __APP_VERSION__: JSON.stringify(require('./package.json').version) },
  logLevel: 'info',
});
for (const f of ['index.html', 'style.css']) fs.copyFileSync(path.join(__dirname, 'src', f), path.join(out, f));
for (const f of ['config.xml', 'icon.png', 'start.webp', 'tmdb.svg']) fs.copyFileSync(path.join(__dirname, 'assets', f), path.join(out, f));
const birds = path.join(out, 'parrot');
fs.mkdirSync(birds);
for (const f of fs.readdirSync(path.join(__dirname, 'assets', 'parrot'))) fs.copyFileSync(path.join(__dirname, 'assets', 'parrot', f), path.join(birds, f));
const fonts = path.join(out, 'fonts');
fs.mkdirSync(fonts);
for (const f of fs.readdirSync(path.join(__dirname, 'assets', 'fonts'))) fs.copyFileSync(path.join(__dirname, 'assets', 'fonts', f), path.join(fonts, f));
// libass, which draws styled subtitles: the website's copy.
const libass = path.join(__dirname, '..', 'server', 'web', 'js', 'vendor', 'libass');
fs.mkdirSync(path.join(out, 'libass'));
for (const f of fs.readdirSync(libass)) fs.copyFileSync(path.join(libass, f), path.join(out, 'libass', f));
console.log('built', out);
