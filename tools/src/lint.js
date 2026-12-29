/**
 * Finds the mistakes in a file, and what is legal but probably not what was meant. The command line
 * and the language server both ask here, so that an editor and a build agree.
 */
import { existsSync, readFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { isBlank } from './chars.js';
import { parse, walk } from './parse.js';

export const SEVERITIES = ['error', 'warning', 'info'];
export const CONFIG_FILE = '.xonlint.json';

/** The rules, with how serious each is unless the configuration says otherwise. */
export const RULES = {
  'unused-prefix': 'warning',
  'repeated-namespace': 'warning',
  'text-beside-empty': 'warning',
  'misleading-indent': 'warning',
  'xml-escape': 'warning',
  'missing-space': 'info',
  'says-nothing': 'info',
};

const CHECKS = {
  'unused-prefix': unusedPrefix,
  'repeated-namespace': repeatedNamespace,
  'text-beside-empty': textBesideEmpty,
  'misleading-indent': misleadingIndent,
  'xml-escape': xmlEscape,
  'missing-space': missingSpace,
  'says-nothing': saysNothing,
};

/**
 * Checks a text, or a tree that parse() made of one. Gives { rule, severity, message, start, end,
 * related } in the order of the file. A mistake that makes the file invalid has no rule and can't be
 * turned off. `related` is another place that the message is about, as { message, offset }.
 */
export function lint(source, rules = {}) {
  const document = typeof source === 'string' ? parse(source) : source;
  const found = document.errors.map(({ message, start, end, repairedAt, opens }) => ({
    rule: null, severity: 'error', message, start, end,
    related: repairedAt === undefined ? null
      : { message: `Read as if it ${opens ? 'opened' : 'ended'} here`, offset: repairedAt },
  }));
  // A guess at what a broken file means is no ground for more complaints about it.
  if (found.length === 0) {
    for (const [rule, check] of Object.entries(CHECKS)) {
      const severity = rules[rule] ?? RULES[rule];
      if (severity === 'off') continue;
      for (const { start, end, message, related = null } of check(document)) {
        found.push({ rule, severity, message, start, end, related });
      }
    }
  }
  return found.sort((a, b) => a.start - b.start || a.end - b.end);
}

/** Reads the nearest configuration at or above a folder: { rules, file }. */
export function configurationFor(folder) {
  for (let at = resolve(folder); ; at = dirname(at)) {
    const file = join(at, CONFIG_FILE);
    if (existsSync(file)) return { file, rules: rulesFrom(readFileSync(file, 'utf8'), file) };
    if (dirname(at) === at) return { file: null, rules: {} };
  }
}

function rulesFrom(json, file) {
  let read;
  try {
    read = JSON.parse(json);
  } catch (e) {
    throw new Error(`${file}: ${e.message}`);
  }
  const rules = read?.rules ?? {};
  for (const [rule, severity] of Object.entries(rules)) {
    if (!(rule in RULES)) {
      throw new Error(`${file}: there is no rule '${rule}'. They are ${Object.keys(RULES).join(', ')}`);
    }
    if (severity !== 'off' && !SEVERITIES.includes(severity)) {
      throw new Error(`${file}: '${rule}' is "off", "info", "warning" or "error", not `
        + JSON.stringify(severity));
    }
  }
  return rules;
}

// --------------------------------------------------------------------------------------- The rules

function* elements(document) {
  for (const node of walk(document)) if (node.kind === 'element') yield node;
}

/** A prefix that no name uses, and that no value or text seems to mention either. */
function* unusedPrefix(document) {
  const used = new Set();
  const declared = [];
  const inDoctype = new Set();
  for (const node of walk(document)) {
    if (node.kind === 'element') {
      used.add(node.binding);
      for (const a of node.attributes) used.add(a.binding);
      declared.push(...node.declared);
      // One that only repeats it is reported as such, and stands in its way.
      for (const { outer, uri } of node.declared) if (outer?.uri === uri) used.add(outer);
    } else if (node.kind === 'declaration') {
      for (const name of node.names) inDoctype.add(name.prefix);
    }
  }
  for (const binding of declared) {
    const { prefix, attribute, element } = binding;
    if (prefix === '' || used.has(binding) || !attribute.specified || inDoctype.has(prefix)
      || mentions(element, prefix)) continue;
    yield {
      start: attribute.start, end: attribute.end,
      message: `nothing uses the prefix '${prefix}'`,
    };
  }
}

/**
 * Whether a value or text under this element may use the prefix, as XSLT and XML Schema do in
 * select="p:book", and in lists of prefixes such as exclude-result-prefixes="p q".
 */
function mentions(element, prefix) {
  const escaped = prefix.replace(/[.\-]/g, '\\$&');
  const mention = new RegExp(`(?:^|[^\\p{L}\\p{N}_.\\-:])${escaped}:[\\p{L}_*]|(?:^|\\s)${escaped}(?:\\s|$)`, 'u');
  for (const node of walk(element)) {
    if (node.kind === 'text' && mention.test(node.value)) return true;
    if (node.kind === 'element'
      && node.attributes.some((a) => !a.declares && mention.test(a.value))) return true;
  }
  return false;
}

/** A namespace declared again where it is already in force. */
function* repeatedNamespace(document) {
  for (const element of elements(document)) {
    for (const { prefix, uri, attribute, outer } of element.declared) {
      if (!attribute.specified || !outer || outer.uri !== uri) continue;
      yield {
        start: attribute.start, end: attribute.end,
        message: (prefix === '' ? 'this is already the default namespace here'
          : `'${prefix}' already stands for this namespace here`),
        related: outer.attribute && { message: 'It was declared here', offset: outer.attribute.start },
      };
    }
  }
}

/** Text right after an empty element, on the same line, looks as if it were inside it. */
function* textBesideEmpty(document) {
  const { text, lines } = document;
  for (const parent of elements(document)) {
    // Without a space after the '[' it is minified, and nobody reads that.
    if (parent.open < 0 || !/\s/.test(text[parent.open + 1])) continue;
    for (let i = 1; i < parent.children.length; i++) {
      const node = parent.children[i];
      const before = parent.children[i - 1];
      if (node.kind !== 'text' || lines.at(before.end).line !== lines.at(node.start).line
        || (node.value.includes('\n') && isBlank(node.value)) || node.value === '') continue;
      if (before.kind === 'element' && before.open < 0) {
        const name = before.name.text;
        yield {
          start: node.start, end: node.end,
          message: `this text comes after '${name}' and is not in it. Give it its own line, or put it`
            + ` in [ ] if it belongs to '${name}'`,
        };
      } else if (before.kind === 'comment' || before.kind === 'instruction') {
        yield {
          start: node.start, end: node.end,
          message: 'this text is not part of the '
            + `${before.kind === 'comment' ? 'comment' : 'instruction'} in front of it. Give it its`
            + ' own line',
        };
      }
    }
  }
}

/**
 * Indentation that tells another story than the brackets. Indentations are compared only where one
 * begins with the other, so tabs and spaces never need a width.
 */
function* misleadingIndent(document) {
  const { text, lines } = document;
  const place = (offset) => {
    const { line } = lines.at(offset);
    const start = lines.starts[line] + (line === 0 && text[0] === '\ufeff' ? 1 : 0);
    const indent = /^[ \t]*/.exec(text.slice(start, offset))[0];
    return { line, indent, startsLine: start + indent.length === offset };
  };
  const all = [];
  for (const node of walk(document)) if (node !== document) all.push([node, place(node.start)]);
  if (all.every(([, p]) => p.indent === '' || !p.startsLine)) return; // Nothing is indented at all.
  const places = new Map(all);

  for (const [parent, at] of all) {
    if (!(parent.open >= 0)) continue;
    const name = parent.name.text;
    let before = null; // the empty element that began the line above
    for (const node of parent.children) {
      const { line, indent, startsLine } = places.get(node);
      if (!startsLine) {
        before = null;
        continue;
      }
      if (line > at.line && at.indent.startsWith(indent)) {
        yield {
          start: node.start, end: headEnd(node),
          message: `this is inside '${name}', but it isn't indented further`,
          related: { message: `'${name}' opened here`, offset: parent.start },
        };
      } else if (before && indent !== before.indent && indent.startsWith(before.indent)) {
        const empty = before.node.name.text;
        yield {
          start: node.start, end: headEnd(node),
          message: `this is indented as if it were inside '${empty}', but '${empty}' has no '['`,
          related: { message: `'${empty}' ended here`, offset: before.node.end },
        };
        continue; // What follows at this depth is compared with the same element.
      }
      before = node.kind === 'element' && node.open < 0 ? { node, indent } : null;
    }
    const end = place(parent.close);
    if (end.startsLine && end.line > at.line && end.indent !== at.indent
      && at.indent.startsWith(end.indent)) {
      yield {
        start: parent.close, end: parent.close + 1,
        message: `this ']' closes '${name}', but it isn't indented like it`,
        related: { message: `'${name}' opened here`, offset: parent.start },
      };
    }
  }
}

const headEnd = (node) => (node.kind === 'element' ? node.name.end : node.start + 1);

/** XML's escapes mean nothing in XON. */
function* xmlEscape(document) {
  const escape = /&(?:(amp|lt|gt|quot|apos)|#(\d{1,7})|#x([0-9a-f]{1,6}));/gi;
  const characters = { amp: '&', lt: '<', gt: '>', quot: '\\"', apos: "'" };
  for (const node of walk(document)) {
    const strings = node.kind === 'text' ? [[node.start, node.end]]
      : node.kind === 'element' ? node.attributes.filter((a) => a.specified)
        .map((a) => [a.valueStart, a.end]) : [];
    for (const [start, end] of strings) {
      // One is enough to see what the whole string was meant to be.
      const match = new RegExp(escape).exec(document.text.slice(start, end));
      if (!match) continue;
      const [whole, name, decimal, hexadecimal] = match;
      const code = decimal ? parseInt(decimal, 10) : parseInt(hexadecimal, 16);
      const meant = name ? characters[name.toLowerCase()]
        : code > 0x20 && code <= 0x10ffff && !(code >= 0x7f && code < 0xa1)
          ? String.fromCodePoint(code) : null;
      yield {
        start: start + match.index, end: start + match.index + whole.length,
        message: `'${whole}' is plain text in XON, not a character`
          + (meant ? `. Write ${meant} if that is what it stands for` : ''),
      };
    }
  }
}

/**
 * Two words that touch, as in "Hello" b [ "world" ], where the space between the nodes looks as if
 * it were part of the text. Only for scripts that put spaces between words.
 */
function* missingSpace(document) {
  const word = String.raw`(?:\p{Script=Latin}|\p{Script=Greek}|\p{Script=Cyrillic}){2}`;
  const endsWithWord = new RegExp(`${word}$`, 'u');
  const startsWithWord = new RegExp(`^${word}`, 'u');
  for (const parent of elements(document)) {
    for (let i = 1; i < parent.children.length; i++) {
      const [before, after] = [parent.children[i - 1], parent.children[i]];
      if ((before.kind === 'text') === (after.kind === 'text')) continue;
      if (!endsWithWord.test(edge(before, -1)) || !startsWithWord.test(edge(after, 0))) continue;
      const start = before.kind === 'text' ? before.start : after.start;
      const end = before.kind === 'text' ? before.end : after.end;
      const words = [/\p{L}+$/u.exec(edge(before, -1))[0], /^\p{L}+/u.exec(edge(after, 0))[0]];
      yield {
        start, end,
        message: `'${words.join('')}' is one word here. A space between them goes inside the quotes`,
      };
    }
  }
}

/** The text that this node begins (0) or ends (-1) with, if it does that with text. */
function edge(node, at) {
  while (node?.kind === 'element') node = node.children.at(at);
  return node?.kind === 'text' ? node.value : '';
}

/** Brackets around nothing, and text that is empty. */
function* saysNothing(document) {
  for (const node of walk(document)) {
    if (node.kind === 'element' && node.open >= 0
      && node.children.every((c) => c.kind === 'text' && c.value === '')) {
      yield {
        start: node.open, end: node.close + 1,
        message: `'${node.name.text}' is empty, so it needs no brackets`,
      };
    } else if (node.kind === 'text' && node.value === ''
      && node.parent.children.some((c) => c.kind !== 'text' || c.value !== '')) {
      yield { start: node.start, end: node.end, message: 'this text is empty and says nothing' };
    }
  }
}
