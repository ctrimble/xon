/** What an editor asks about a file, in offsets. server.js turns these into the protocol's words. */
import { comment, lineEnd, skipSpace, unescaped } from './ahead.js';
import { isNamePart } from './chars.js';
import { walk } from './parse.js';

/** Deeper elements are left out of the outline, since nobody could read them there. */
const OUTLINE_DEPTH = 100;

/** The elements as a tree of { name, detail, start, end, nameStart, nameEnd, children }. */
export function outline(document) {
  const top = [];
  const waiting = [[document, top, 0]];
  while (waiting.length > 0) {
    const [parent, into, depth] = waiting.pop();
    for (const node of parent.children) {
      if (node.kind !== 'element') continue;
      const children = [];
      if (node.name) {
        into.push({
          name: node.name.text, detail: detailOf(node), start: node.start,
          end: Math.max(node.end, node.name.end), nameStart: node.name.start, nameEnd: node.name.end,
          children,
        });
      }
      if (depth < OUTLINE_DEPTH) waiting.push([node, node.name ? children : into, depth + 1]);
    }
  }
  return top;
}

/** What tells an element from others of its name: an identifying attribute, or its text. */
function detailOf(node) {
  for (const wanted of ['id', 'name', 'key', 'match', 'select', 'ref', 'type']) {
    const a = node.attributes.find((x) => x.name.local === wanted && !x.declares);
    if (a?.value) return short(a.value);
  }
  const first = node.children[0];
  return node.children.length === 1 && first.kind === 'text' ? short(first.value) : '';
}

function short(text) {
  const line = text.trim().replace(/\s+/g, ' ');
  return line.length > 60 ? line.slice(0, 59) + '…' : line;
}

/**
 * The parts that can fold: { startLine, endLine, comment }. The line of the last ']' stays. Comments
 * with // on lines of their own, one below the other, fold as one.
 */
export function folds(document) {
  const { lines, text } = document;
  const found = [];
  let run = null; // the last of these
  for (const node of walk(document)) {
    if (node === document) continue;
    if (node.kind === 'comment' && text.startsWith('//', node.start)) {
      const { line } = lines.at(node.start);
      if (!/^\s*$/.test(text.slice(lines.starts[line], node.start))) continue;
      if (run?.endLine !== line - 1 || run.parent !== node.parent) {
        run = { startLine: line, endLine: line, comment: true, parent: node.parent };
      } else {
        if (run.startLine === run.endLine) found.push(run);
        run.endLine = line;
      }
      continue;
    }
    const startLine = lines.at(node.start).line;
    let endLine = lines.at(Math.max(node.start, node.end - 1)).line;
    if (node.close >= 0) {
      const before = text.slice(lines.starts[endLine], node.close);
      if (/^\s*$/.test(before)) endLine--;
    }
    if (endLine > startLine) found.push({ startLine, endLine, comment: node.kind === 'comment' });
  }
  return found;
}

/**
 * Puts the lines from one place to another in a comment, or takes them out of the one they are in:
 * { start, end, text }. A comment in those lines is escaped, so that doing it again gives them back.
 * What editors do by themselves would leave the marks of the inner one out.
 */
export function toggleComment(document, from, to) {
  const { lines, text } = document;
  const first = lines.starts[lines.at(from).line];
  let last = lines.at(to);
  if (to > from && last.column === 0) last = lines.at(to - 1); // Nothing of that line is selected.
  let end = lineEnd(text, lines.starts[last.line]);
  let start = Math.min(skipSpace(text, first), end);
  end = start + text.slice(start, end).trimEnd().length;

  const comments = [...walk(document)]
    .filter((n) => n.kind === 'comment' && n.start <= end && start <= n.end);
  const alone = (n) => /^\s*$/.test(text.slice(lines.starts[lines.at(n.start).line], n.start))
    && /^\s*$/.test(text.slice(n.end, lineEnd(text, n.end)));
  const around = comments.find((n) => n.start <= start && end <= n.end && alone(n)
    && /^\/\*[^]*\*\/$/.test(text.slice(n.start, n.end)));
  if (around) {
    const raw = text.slice(around.start + 2, around.end - 2).replace(/^ /, '').replace(/ $/, '');
    return { start: around.start, end: around.end, text: unescaped(raw) };
  }
  const written = text.slice(start, end);
  if (written !== '' && written.split(/\r\n?|\n/).every((l) => /^\s*(?:\/\/|$)/.test(l))) {
    return { start, end, text: written.replace(/^([ \t]*)\/\/ ?/gm, '$1') };
  }
  for (const n of comments) {
    start = Math.min(start, n.start);
    end = Math.max(end, n.end);
  }
  return { start, end, text: comment(` ${text.slice(start, end)} `) };
}

/**
 * The element names that could go here: { start, end, names }, or null where no element can be. Names
 * that are used under the same parent come first.
 */
export function elementNames(document, offset) {
  const { text } = document;
  let start = offset;
  while (start > 0 && (isNamePart(before(text, start)) || text[start - 1] === ':')) {
    start -= before(text, start) > 0xffff ? 2 : 1;
  }
  if ('&?!%#=/'.includes(text[start - 1] ?? ' ')) return null;
  const parent = blockAt(document, start);
  if (parent === null || (parent === document && document.root && document.root.start !== start)) {
    return null;
  }
  const uses = new Map(); // how often each name is used, and how often under the same parent
  for (const node of walk(document)) {
    if (node.kind !== 'element' || !node.name || node.name.whole === false
      || node.start === start) continue;
    const { prefix, text: name } = node.name;
    if (prefix !== '' && !parent.bindings.has(prefix)) continue;
    const use = uses.get(name) ?? { here: 0, anywhere: 0 };
    use.anywhere++;
    if (node.parent.name && node.parent.name.text === parent.name?.text) use.here++;
    uses.set(name, use);
  }
  const names = [...uses].sort(([a, x], [b, y]) =>
    y.here - x.here || y.anywhere - x.anywhere || (a < b ? -1 : 1)).map(([name]) => name);
  return { start, end: offset, names };
}

function before(text, i) {
  const c = text.charCodeAt(i - 1);
  return c >= 0xdc00 && c <= 0xdfff && i > 1 ? text.codePointAt(i - 2) : c;
}

/** The innermost element, or the document, with this place between its children. Else null. */
function blockAt(document, offset) {
  let block = document;
  while (true) {
    const inside = block.children.find((n) => n.start < offset && offset < n.end
      || (n.kind === 'comment' && offset === n.end && document.text.startsWith('//', n.start))
      || (n.close === -1 && n.open >= 0 && n.start < offset && offset <= n.end));
    if (!inside) return block;
    if (inside.kind !== 'element' || inside.open < 0 || offset <= inside.open) {
      // In a header, a name is an attribute's until something shows that it isn't.
      const header = inside.kind === 'element' && !inside.attributes.some((a) =>
        a.specified && a.start < offset && offset < a.end);
      return header && offset !== inside.start ? block : null;
    }
    block = inside;
  }
}
