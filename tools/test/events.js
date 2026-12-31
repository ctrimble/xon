import { declaredPrefix } from '../src/parse.js';

const DECLARED = {
  elementDecl: 'element declaration', attributeDecl: 'attribute declaration',
  internalEntityDecl: 'entity', externalEntityDecl: 'external entity', notationDecl: 'notation',
  unparsedEntityDecl: 'unparsed entity', comment: 'comment', processingInstruction: 'instruction',
  skippedEntity: 'entity reference',
};

/**
 * Lists what a tree says, one line per item, just as the EventRecorder of the Java version lists
 * what its readers say.
 */
export function eventsOf(document) {
  const events = [];
  let text = '';
  const add = (...parts) => {
    if (text !== '') events.push('text ' + text);
    text = '';
    events.push(parts.join(' | '));
  };
  /** What a DOCTYPE says, which a handler of ../../js/xon.js would be called with. */
  const declared = (event, ...details) => {
    if (event !== 'startEntity' && event !== 'endEntity') add(DECLARED[event], ...details.map(String));
  };
  const early = document.children.filter((n) => n.early);
  let first = true;

  const say = (node) => {
    if (node.calls) node.calls.forEach((call) => declared(...call));
    else if (node.value === null) add('entity reference', node.name);
    else text += node.value;
  };

  const open = (e) => {
    const prefixes = e.declared.map((b) => [b.prefix, b.uri]).sort(([a], [b]) => (a < b ? -1 : 1));
    add('element', e.binding.uri, e.name.local, e.name.text,
      `prefixes {${prefixes.map((p) => p.join('=')).join(', ')}}`);
    for (const a of e.attributes) {
      const xmlns = declaredPrefix(a.name.text) !== null;
      add('attribute', xmlns ? 'xmlns' : a.binding?.uri ?? '', a.name.text, a.type,
        a.specified ? 'specified' : 'default', a.value);
    }
    for (const b of e.declared) {
      if (!b.attribute) add('attribute', 'xmlns', `xmlns:${b.prefix}`, 'CDATA', 'specified', b.uri);
    }
    if (first) early.forEach(say);
    first = false;
  };

  const waiting = [...document.children].reverse().map((node) => ({ node }));
  while (waiting.length > 0) {
    const { node, end } = waiting.pop();
    if (end) {
      add(...end);
      continue;
    }
    if (node.early) continue;
    switch (node.kind) {
      case 'element':
        if (node.name) {
          open(node);
          waiting.push({ end: ['end', node.name.text] });
        }
        for (const child of [...node.children].reverse()) waiting.push({ node: child });
        break;
      case 'text': case 'reference': say(node); break;
      case 'comment': add('comment', node.value); break;
      case 'instruction': add('instruction', node.target, node.value); break;
      case 'properties':
        if (node.values.some((v) => v !== null)) add('document', ...node.values.map(String));
        break;
      case 'doctype':
        add('doctype', node.name.text, ...node.values.map(String));
        waiting.push({ end: ['end doctype'] });
        for (const child of [...node.children].reverse()) waiting.push({ node: child });
        break;
      case 'declaration': say(node); break;
      default: throw new Error(node.kind);
    }
  }
  return events;
}
