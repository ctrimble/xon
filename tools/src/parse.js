/**
 * Reads XON into a tree and carries on after a mistake, so that an editor has something to work
 * with while a file is half typed.
 *
 * A file without mistakes is read as the strict readers do. A broken one is repaired by the rules in
 * ../../spec/RECOVERY.md, so its tree says what the Java reader's best effort mode says.
 *
 *   document     { kind, children, root, errors, repairs, text, lines, bindings }
 *   element      { kind, name, attributes, children, open, close, declared, bindings, binding }
 *   text         { kind, value }                 without its quotes and escapes
 *   comment      { kind, value }
 *   instruction  { kind, target, value }
 *   reference    { kind, name, value, calls }    with a value where it is read as text instead
 *   properties   { kind, attributes, values }    of <?xml: version, encoding, standalone
 *   doctype      { kind, name, values, children, open, close }   values: public and system identifier
 *   declaration  { kind, keyword, names, calls }
 *
 * Every node has start, end and parent. `open` and `close` are where the brackets are, or -1. A name
 * is { text, prefix, local, start, end }, and an attribute { name, value, start, end, valueStart,
 * type, binding, declares, specified }. A binding is what a prefix means: { prefix, uri, element,
 * attribute, outer }. `calls` are the SAX events that a declaration or a parameter entity stands for:
 * [name, ...arguments].
 *
 * In a repaired document, text in front of the root that belongs in it has "early" set, and a comment
 * from inside an element's start, which goes in front of it, has "moved". An element without a name is
 * a '[' that follows none. One that should have had a '[' has it where it was added.
 *
 * A mistake is { message, start, end, place }. `place` is where the Java reader reports it. If it was
 * repaired somewhere else, that is repairedAt, and `opens` is set if that is a missing '['. `errors`
 * has those worth showing to a person, and `repairs` all of them.
 */
import { mend } from './mend.js';
import { Mistake, Reader } from './read.js';

export { declaredPrefix, Lines, walk } from './read.js';

export function parse(text) {
  try {
    return new Reader(text).document();
  } catch (e) {
    if (!(e instanceof Mistake)) throw e;
    return mend(text);
  }
}

/** The first mistake as the strict readers find it, or null. Used to check one by the others. */
export function firstStrictly(text) {
  try {
    new Reader(text).document();
    return null;
  } catch (e) {
    if (!(e instanceof Mistake)) throw e;
    return { message: e.message, strictly: e.offset };
  }
}
