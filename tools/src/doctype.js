/**
 * Reads a DOCTYPE into the tree that parse.js describes, with the reader that ../../js/xon.js has for
 * it. mend-doctype.js carries on where this stops.
 */
import { XonDoctypeReader } from '../../js/xon.js';
import { Mistake } from './mistake.js';

export class Doctype extends XonDoctypeReader {
  /** Takes what reads the rest of the document. It is at the DOCTYPE, and will be behind it. */
  constructor(reader) {
    super(reader.text, {});
    this.reader = reader;
    this.pos = reader.pos;
    this.xml11 = reader.xml11;
    this.standalone = reader.standalone;
    this.node = null;
    this.start = this.pos;
    /** The names in the declaration that is being read, and what it says. */
    this.names = [];
    this.calls = [];
  }

  error(message) {
    return new Mistake(message, this.offset());
  }

  read() {
    this.doctype();
    this.reader.pos = this.pos;
  }

  /** Lets the reader of the rest go on from here for a while. */
  outside(read) {
    this.reader.pos = this.pos;
    const result = read(this.reader);
    this.pos = this.reader.pos;
    return result;
  }

  send(event, ...details) {
    if (event === 'startDTD') this.opened(...details);
    else if (event === 'endDTD') this.closed();
    else this.calls.push([event, ...details]);
  }

  opened(name, publicId, systemId) {
    this.outside((reader) => {
      this.node = reader.add('doctype', this.start, {
        name: this.names[0], values: [publicId, systemId], children: [], open: -1, close: -1,
        bindings: reader.top.bindings,
      });
      if (this.text[this.pos - 1] === '[') this.node.open = this.pos - 1;
      reader.parent = this.node;
    });
  }

  closed() {
    this.node.end = this.pos;
    this.reader.parent = this.node.parent;
  }

  subset() {
    super.subset();
    this.node.close = this.pos - 1;
  }

  qName(what) {
    const start = this.pos;
    const text = super.qName(what);
    const [prefix, local] = text.includes(':') ? text.split(':') : ['', text];
    this.names.push(this.inputs.length > 0 ? { text, prefix, local, start: -1, end: -1 }
      : { text, prefix, local, start, end: this.pos });
    return text;
  }

  attributeDeclaration(element, name, ...details) {
    super.attributeDeclaration(element, name, ...details);
    this.attributeTypes.get(element).get(name).name ??= this.names.at(-1);
  }

  instruction() {
    this.outside((reader) => reader.instruction());
  }

  /** What the text of a parameter entity says belongs to the reference to it. */
  markup() {
    if (this.inputs.length > 0) {
      super.markup();
      return;
    }
    this.start = this.pos;
    this.names = [];
    this.calls = [];
    super.markup();
    this.add();
  }

  add() {
    const { start, calls, names } = this;
    if (calls.length === 0) return; // An instruction, which is in its place already.
    this.outside((reader) => {
      const [event, name] = calls[0];
      if (event === 'comment') {
        reader.add('comment', start, { value: name });
      } else if (event === 'skippedEntity' || event === 'startEntity') {
        reader.add('reference', start, { name, value: null, calls });
      } else {
        const keyword = this.text.slice(start + 2).match(/^[A-Z]*/)[0];
        reader.add('declaration', start, { keyword, names, calls });
      }
    });
  }
}
