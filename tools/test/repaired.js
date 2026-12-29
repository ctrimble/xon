import { DEFAULT_STYLE, readXon, XonWriter } from '../../js/xon.js';
import { declaredPrefix } from '../src/parse.js';

/** Writes what a tree says, to see that a repaired document needs no more repairs. */
export function written(document) {
  const out = new XonWriter({ minified: false, style: DEFAULT_STYLE });
  send(document, out);
  return out.toString();
}

function send(document, handler) {
  handler.startDocument?.();
  let first = true;
  const early = document.children.filter((n) => n.early);
  const say = ({ name, value }) => {
    if (value === null) handler.skippedEntity(name);
    else handler.characters(value);
  };
  const visit = (nodes) => {
    for (const n of nodes) {
      if (n.kind === 'element') {
        if (!n.name) {
          visit(n.children);
          continue;
        }
        for (const b of n.declared) handler.startPrefixMapping?.(b.prefix, b.uri);
        const attributes = n.attributes.map((a) => ({
          uri: a.binding?.uri ?? '', localName: declaredPrefix(a.name.text) === null ? a.name.local : '',
          qName: a.name.text, type: a.type, value: a.value, specified: a.specified,
        }));
        handler.startElement(n.binding.uri, n.name.local, n.name.text, attributes);
        if (first) early.forEach(say);
        first = false;
        visit(n.children);
        handler.endElement(n.binding.uri, n.name.local, n.name.text);
      } else if (n.early) {
        // The root has it.
      } else if (n.kind === 'text') {
        handler.characters(n.value);
      } else if (n.kind === 'comment') {
        handler.comment(n.value);
      } else if (n.kind === 'instruction') {
        handler.processingInstruction(n.target, n.value);
      } else if (n.kind === 'reference') {
        say(n);
      } else if (n.kind === 'properties') {
        if (n.values.some((v) => v !== null)) handler.declaration(...n.values);
      } else if (n.kind === 'doctype') {
        handler.startDTD(n.name.text, ...n.values);
        visit(n.children);
        handler.endDTD();
      } else if (n.kind === 'declaration') {
        const [name, second] = n.names.map((x) => x.text);
        if (n.keyword === 'element') handler.elementDecl(name, n.value);
        else if (n.keyword === 'attribute') handler.attributeDecl(name, second, ...n.values);
        else if (n.keyword === 'notation') handler.notationDecl(name, ...n.values);
        else if (n.value !== null) handler.internalEntityDecl(name, n.value);
        else if (n.values[2] === null) handler.externalEntityDecl(name, n.values[0], n.values[1]);
        else handler.unparsedEntityDecl(name, ...n.values);
      }
    }
  };
  visit(document.children);
  handler.endDocument();
}

export { readXon };
