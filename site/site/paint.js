/** Colors for XML and XON, and spans around each element so that the two sides can be matched. */

const escapeHtml = (s) => s.replace(/[&<>"]/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' })[c]);

const NAME = String.raw`[^\s<>/=?!&"'[\]#]+`;

/** Rules are [mode, pattern, kind, next mode]. The first that fits at a place wins. */
const XML_RULES = [
  ['out', /<!--[^]*?(?:-->|$)/y, 'note'],
  ['out', /<\?[^]*?(?:\?>|$)/y, 'decl'],
  ['out', /<!\[CDATA\[[^]*?(?:\]\]>|$)/y, 'text'],
  ['out', /<!DOCTYPE/y, 'decl', 'doctype'],
  ['out', /<\/[^>]*>?/y, 'end'],
  ['out', new RegExp(`<(?:${NAME})?`, 'y'), 'open', 'tag'],
  ['out', /&[^\s;<&]*;?/y, 'ref'],
  ['out', /\s+/y, null],
  ['out', /[^<&]+/y, 'text'],
  ['tag', /\s+/y, null],
  ['tag', /\/>/y, 'close', 'out'],
  ['tag', />/y, 'name', 'out'],
  ['tag', /"[^"]*"?|'[^']*'?/y, 'value'],
  ['tag', /=/y, 'plain'],
  ['tag', new RegExp(NAME, 'y'), 'attr'],
  ['doctype', /\[/y, 'decl', 'subset'],
  ['doctype', />/y, 'decl', 'out'],
  ['doctype', /"[^"]*"?|'[^']*'?/y, 'value'],
  ['doctype', /[^[>"']+/y, 'plain'],
  ['subset', /<!--[^]*?(?:-->|$)/y, 'note'],
  ['subset', /<\?[^]*?(?:\?>|$)/y, 'decl'],
  ['subset', /\]/y, 'decl', 'doctype'],
  ['subset', /<!\w*|>/y, 'decl'],
  ['subset', /"[^"]*"?|'[^']*'?/y, 'value'],
  ['subset', /[^<>\]"']+|</y, 'plain'],
];

const STRING = /"(?:[^"\\]|\\[^])*"?/y;
const XON_RULES = [
  ['value', /\s+/y, null],
  ['value', STRING, 'value', 'out'],
  ['value', /(?=[^\s"])/y, null, 'out'],
  ['data', /\s+/y, null],
  ['data', STRING, 'value', 'out'],
  ['data', /(?=[^\s"])/y, null, 'out'],
  ['out', /\s+/y, null],
  ['out', STRING, 'text'],
  ['out', /\/\*[^]*?(?:\*\/|$)/y, 'note'],
  ['out', /\/\/[^\r\n]*/y, 'note'],
  ['out', /\?[^\s"[\]=#?!&/]*/y, 'decl', 'data'],
  ['out', /![^\s"[\]=#?!&/]*/y, 'decl'],
  ['out', /&[^\s"[\]=#?!&/]*/y, 'ref'],
  ['out', /=/y, 'plain', 'value'],
  ['out', /\[/y, 'open['],
  ['out', /\]/y, 'close]'],
  ['out', /[^\s"[\]=#?!&/]+(?=\s*=)/y, 'attr'],
  ['out', /[^\s"[\]=#?!&/]+/y, 'word'],
];

function tokens(text, rules) {
  const found = [];
  let mode = 'out';
  let i = 0;
  while (i < text.length) {
    let hit = null;
    for (const [when, pattern, kind, next] of rules) {
      if (when !== mode) continue;
      pattern.lastIndex = i;
      hit = pattern.exec(text);
      if (hit) {
        if (hit[0]) found.push([kind, hit[0]]);
        mode = next ?? mode;
        break;
      }
    }
    if (!hit) found.push(['plain', text[i]]);
    i += hit ? hit[0].length : 1;
  }
  return found;
}

/** How many names after each declaration belong to it and are not elements. */
const DECLARED = { '!doctype': 1, '!element': 1, '!attribute': 2, '!entity': 1, '!notation': 1 };

/**
 * Yields [kind, text] with ['+'] and ['-'] around each element. In XON an element without brackets
 * ends where something other than an attribute begins.
 */
function* structured(text, language) {
  if (language === 'xml') {
    for (const [kind, s] of tokens(text, XML_RULES)) {
      if (kind === 'open') yield* [['+'], ['name', s]];
      else if (kind === 'close') yield* [['name', s], ['-']];
      else if (kind === 'end') yield* [['end', s], ['-']];
      else yield [kind, s];
    }
    return;
  }
  const open = []; // For each bracket, whether an element opened it.
  let waiting = false; // An element has begun and its brackets, if any, haven't.
  let names = 0;
  let declaring = false; // The next string is a declaration's and not text.
  let space = null;
  for (const [kind, s] of tokens(text, XON_RULES)) {
    if (kind === null) {
      space = [null, s];
      continue;
    }
    const goesOn = ['attr', 'plain', 'value', 'open['].includes(kind);
    if (waiting && !goesOn) {
      yield ['-'];
      waiting = false;
    }
    if (space) yield space;
    space = null;
    if (kind === 'word' && names === 0) {
      waiting = true;
      yield* [['+'], ['name', s]];
    } else if (kind === 'word') {
      names--;
      yield ['plain', s];
    } else if (kind === 'open[') {
      open.push(waiting);
      waiting = false;
      names = 0;
      yield ['name', s];
    } else if (kind === 'close]') {
      yield ['name', s];
      if (open.pop()) yield ['-'];
    } else {
      yield [kind === 'text' && declaring ? 'value' : kind, s];
      if (kind === 'decl') names = DECLARED[s] ?? 0;
      declaring = s === '!element' || s === '!entity';
    }
  }
  if (waiting) yield ['-'];
  if (space) yield space;
}

const LETTER = {
  name: 'n', attr: 'a', value: 'v', text: 't', note: 'c', decl: 'd', ref: 'r', end: 'e',
};

/** HTML for a <pre>. With match, each element is in a span that carries its number. */
export function paint(text, language, { match = false } = {}) {
  let html = '';
  let number = 0;
  let depth = 0;
  for (const [kind, s] of structured(text, language)) {
    if (kind === '+') {
      number++;
      depth++;
      if (match) html += `<span class="el" data-n="${number}">`;
    } else if (kind === '-') {
      if (depth > 0 && match) html += '</span>';
      depth = Math.max(0, depth - 1);
    } else {
      html += LETTER[kind] ? `<span class="${LETTER[kind]}">${escapeHtml(s)}</span>` : escapeHtml(s);
    }
  }
  if (match) html += '</span>'.repeat(depth);
  return html;
}

export const countElements = (text, language) => [...structured(text, language)].filter(([kind]) => kind === '+').length;
export const endTags = (xml) => tokens(xml, XML_RULES).filter(([kind]) => kind === 'end').map(([, s]) => s);
