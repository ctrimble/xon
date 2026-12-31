/** Renames a namespace prefix everywhere that it means the same namespace. */
import { isNcName } from './chars.js';
import { walk } from './parse.js';

/** Attributes that hold a list of prefixes: XSLT's, and those of Office's markup compatibility. */
const PREFIX_LISTS = /prefixes$|^(?:Ignorable|Requires|MustUnderstand)$/;

/** The prefix under the cursor: { prefix, start, end, binding }, or null. */
export function prefixAt(document, offset) {
  const within = (start, end) => start <= offset && offset <= end;
  for (const node of walk(document)) {
    if (node.kind !== 'element' || !node.name || !within(node.start, node.end)) continue;
    const named = [[node.name, node.binding], ...node.attributes.filter((a) => a.specified)
      .map((a) => [a.name, a.declares ?? a.binding])];
    for (const [name, binding] of named) {
      if (!binding || name.prefix === '') continue;
      const start = name.prefix === 'xmlns' ? name.end - name.local.length : name.start;
      const end = name.prefix === 'xmlns' ? name.end : name.start + name.prefix.length;
      if (within(start, end)) return { prefix: binding.prefix, start, end, binding };
    }
  }
  return null;
}

/** Why the prefix here can't be renamed, or null. */
export function fixed(at) {
  if (at === null) return 'Only a namespace prefix can be renamed';
  if (at.prefix === 'xml') return "XML itself defines the prefix 'xml'";
  if (!at.binding.attribute) return `The prefix '${at.prefix}' is not declared`;
  if (!at.binding.attribute.specified) return `The prefix '${at.prefix}' is declared in the DOCTYPE`;
  return null;
}

/**
 * The edits for a new prefix: { edits, uncertain }, each a list of { start, end, text }. What is
 * uncertain is in values and text, where only the application that reads them knows a prefix. Throws
 * an Error when the new prefix would mean something else.
 */
export function renamePrefix(document, at, prefix) {
  const problem = fixed(at);
  if (problem) throw new Error(problem);
  if (!isNcName(prefix)) throw new Error(`'${prefix}' can't be a prefix`);
  if (/^xml/i.test(prefix)) throw new Error("A prefix that starts with 'xml' is reserved");
  const { binding } = at;
  const old = binding.prefix;
  const edits = [];
  const uncertain = [];
  if (prefix === old) return { edits, uncertain };
  const edit = (list, start) => list.push({ start, end: start + old.length, text: prefix });
  const taken = binding.element.bindings.get(prefix);
  if (binding.element.declared.includes(taken)) {
    throw new Error(`'${prefix}' already stands for ${taken.uri} on the same element`);
  }

  edit(edits, binding.attribute.name.end - old.length);
  const pattern = old.replace(/[.\-]/g, '\\$&');
  const qualified = new RegExp(`(?<![\\p{L}\\p{N}_.\\-:])${pattern}(?=:[\\p{L}_*])`, 'gu');
  const listed = new RegExp(`(?<=^|\\s)${pattern}(?=\\s|$)`, 'gu');
  const mentions = (start, end, regex) => {
    for (const m of document.text.slice(start, end).matchAll(regex)) edit(uncertain, start + m.index);
  };

  for (const node of walk(binding.element)) {
    if (node.kind === 'text') {
      if (node.parent.bindings.get(old) === binding && /^\s*[^\s:]+:[^\s:]+\s*$/.test(node.value)) {
        mentions(node.start + 1, node.end - 1, qualified);
      }
      continue;
    }
    if (node.kind !== 'element') continue;
    for (const { name, binding: used } of [node, ...node.attributes]) {
      if (used === binding) {
        const now = node.bindings.get(prefix);
        if (now && now !== taken) {
          throw new Error(`'${prefix}' stands for ${now.uri} on '${node.name.text}', which uses`
            + ` '${old}' too`);
        }
        edit(edits, name.start);
      } else if (used && used === taken) {
        throw new Error(`'${prefix}' stands for ${taken.uri} on '${node.name.text}', inside`
          + ` '${binding.element.name.text}'`);
      }
    }
    if (node.bindings.get(old) !== binding) continue;
    for (const a of node.attributes) {
      if (!a.specified || a.declares) continue;
      mentions(a.valueStart + 1, a.end - 1, qualified);
      if (PREFIX_LISTS.test(a.name.local)) mentions(a.valueStart + 1, a.end - 1, listed);
    }
  }
  // Names in a DOCTYPE are only text to a DTD, and the prefix is part of them.
  for (const node of walk(document)) {
    const names = node.kind === 'doctype' ? [node.name] : node.kind === 'declaration' ? node.names : [];
    for (const name of names) {
      if (name.start < 0) continue; // From the text of a parameter entity.
      if (name.prefix === old) edit(uncertain, name.start);
      else if (name.prefix === 'xmlns' && name.local === old) edit(uncertain, name.end - old.length);
    }
    if (node.kind === 'declaration' && node.keyword === 'ELEMENT') {
      mentions(node.names[0].end, node.end, qualified);
    }
  }
  return { edits, uncertain };
}
