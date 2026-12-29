/** What an editor asks about a file, in offsets. server.js turns these into the protocol's words. */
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

/** The parts that can fold: { startLine, endLine, comment }. The line of the last ']' stays. */
export function folds(document) {
  const { lines, text } = document;
  const found = [];
  for (const node of walk(document)) {
    if (node === document) continue;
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
 * The element names that could go here: { start, end, names }, or null where no element can be. Names
 * that are used under the same parent come first.
 */
export function elementNames(document, offset) {
  const { text } = document;
  let start = offset;
  while (start > 0 && (isNamePart(before(text, start)) || text[start - 1] === ':')) {
    start -= before(text, start) > 0xffff ? 2 : 1;
  }
  if ('&?!%#='.includes(text[start - 1] ?? ' ')) return null;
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
