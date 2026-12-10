// Same list and matching as the phone app's SubtitleLanguages: ISO 639-2 code as Jellyfin labels
// streams, plus other spellings found in files.
export const LANGUAGES = [
  ['eng', 'English', 'en en-us en-gb'], ['spa', 'Spanish', 'es es-es es-mx es-419'], ['fre', 'French', 'fra fr fr-fr fr-ca'],
  ['ger', 'German', 'deu de'], ['ita', 'Italian', 'it'], ['por', 'Portuguese', 'pt pt-br pt-pt pob'], ['dut', 'Dutch', 'nld nl'],
  ['swe', 'Swedish', 'sv'], ['nor', 'Norwegian', 'nob nno no nb'], ['dan', 'Danish', 'da'], ['fin', 'Finnish', 'fi'],
  ['pol', 'Polish', 'pl'], ['cze', 'Czech', 'ces cs'], ['hun', 'Hungarian', 'hu'], ['rum', 'Romanian', 'ron ro'],
  ['gre', 'Greek', 'ell el'], ['tur', 'Turkish', 'tr'], ['rus', 'Russian', 'ru'], ['ukr', 'Ukrainian', 'uk'],
  ['ara', 'Arabic', 'ar'], ['heb', 'Hebrew', 'he'], ['hin', 'Hindi', 'hi'], ['tha', 'Thai', 'th'], ['vie', 'Vietnamese', 'vi'],
  ['ind', 'Indonesian', 'id'], ['chi', 'Chinese', 'zho zh zh-cn zh-tw chs cht'], ['jpn', 'Japanese', 'ja'], ['kor', 'Korean', 'ko'],
].map((l) => ({ code: l[0], name: l[1], aliases: l[2].split(' ') }));

export function language(code) {
  const c = String(code || '').trim().toLowerCase();
  if (!c) return null;
  return LANGUAGES.filter((l) => l.code === c || l.aliases.indexOf(c) >= 0 || l.name.toLowerCase() === c)[0] || null;
}

export function languageMatches(lang, tag) {
  const t = String(tag || '').trim().toLowerCase();
  return !!lang && !!t && (t === lang.code || lang.aliases.indexOf(t) >= 0 || t === lang.name.toLowerCase());
}
