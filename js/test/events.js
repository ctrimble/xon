import { readXon, readXml } from '../xon.js';

/** Lists what a document says, one line per item, just as the Java version's EventRecorder does. */
export function recorder() {
  const events = [];
  let text = '';
  let prefixes = new Map();
  const add = (...parts) => {
    if (text !== '') events.push('text ' + text);
    text = '';
    events.push(parts.join(' | '));
  };
  return {
    events,
    declaration: (version, encoding, standalone) =>
      add('document', `${version}`, `${encoding}`, `${standalone}`),
    startPrefixMapping: (prefix, uri) => prefixes.set(prefix, uri),
    startElement(uri, localName, qName, attributes) {
      const sorted = [...prefixes].sort(([a], [b]) => (a < b ? -1 : 1));
      add('element', uri, localName, qName, `prefixes {${sorted.map((p) => p.join('=')).join(', ')}}`);
      prefixes = new Map();
      for (const a of attributes) {
        add('attribute', /^xmlns(:|$)/.test(a.qName) ? 'xmlns' : a.uri, a.qName, a.type,
          a.specified ? 'specified' : 'default', a.value);
      }
    },
    endElement: (uri, localName, qName) => add('end', qName),
    characters: (s) => { text += s; },
    comment: (s) => add('comment', s),
    processingInstruction: (target, data) => add('instruction', target, data),
    skippedEntity: (name) => add('entity reference', name),
    startDTD: (name, publicId, systemId) => add('doctype', name, `${publicId}`, `${systemId}`),
    endDTD: () => add('end doctype'),
    elementDecl: (name, model) => add('element declaration', name, model),
    attributeDecl: (element, name, type, use, value) =>
      add('attribute declaration', element, name, type, `${use}`, `${value}`),
    internalEntityDecl: (name, value) => add('entity', name, value),
    externalEntityDecl: (name, publicId, systemId) =>
      add('external entity', name, `${publicId}`, `${systemId}`),
    notationDecl: (name, publicId, systemId) => add('notation', name, `${publicId}`, `${systemId}`),
    unparsedEntityDecl: (name, publicId, systemId, notation) =>
      add('unparsed entity', name, `${publicId}`, `${systemId}`, notation),
  };
}

export function xonEvents(text) {
  const r = recorder();
  readXon(text, r);
  return r.events;
}

export function xmlEvents(xml) {
  const r = recorder();
  readXml(xml, r);
  return r.events;
}
