# XON for JavaScript

**More information per byte, but not terse.**

Reads and writes XON (XML Object Notation) and XML, in Node and in a browser. It is one module with
no dependencies, `xon.js`. [GRAMMAR.md](../spec/GRAMMAR.md) defines version 0.5 of the format, and this
gives the same bytes as the [Java version](../java).

```js
import { toXon, toXml, copy, format } from './xon.js';

toXon('<a b="1"><c/></a>');            // a b="1" [\n  c\n]
toXml('a b="1" [ c ]');                // <a b="1"><c/></a>
toXon(xml, { tidy: true, attributes: 'own-lines' });
```

`copy` parses and writes again and keeps your spacing between nodes. `format` lays a document out
afresh, and keeps only the blank lines between nodes, as one each. `tidy` keeps those in both
directions. The options are the Java command line's: `tidy`, `minified`, and `attributes`, which is
`'guess'` (the default), `'one-line'`, `'own-lines'` or a number of characters.

Comments are written as in C. `/* text */` is `<!-- text -->`, and `// text` reads as the same thing. A
`//` always comes back out as `/* */`, and only `*/` needs an escape, as `*\/`. Instructions,
the DOCTYPE and references to entities are written as in XML.

On a command line: `node cli.js to-xon --tidy in.xml out.xon`, with `to-xml`, `copy`, `format` and
`help` as well.

## Events

`readXon(text, handler)` and `readXml(xml, handler)` report a document as events with the names
that SAX uses, and `XonWriter` and `XmlWriter` are handlers that write it. So anything can go in
between. The top of `xon.js` lists the events.

```js
const writer = new XonWriter();
readXml(xml, writer);
writer.toString();
```

A mistake is a `MarkupError` with a `line` and a `column`.

## XML in

Node has no XML parser. A browser's gives a DOM, which has already lost the XML declaration, the
declarations in the DOCTYPE and references that weren't expanded. So the module has a small parser of
its own for XML 1.0 and 1.1 with namespaces. It doesn't validate and never loads another file. It
also takes a file's bytes, and works out the encoding.

A library would have been a dependency, and the usual ones for Node leave the DOCTYPE as one string.

One thing can still be lost, as in Java: an entity used in an attribute, when only an external DTD
declares it. `readXml` returns those as `lostReferences`.

## The DOM

`toDom(xon)` gives `{ document, lost }` and `fromDom(node)` goes back. `DomBuilder` and `readDom`
do the same with events. A DOM keeps attribute order. `lost` lists what it has no place for:

- the XML declaration
- everything declared in the DOCTYPE, though its name and identifiers stay
- references that weren't expanded
- which attributes came from a default
- spacing between nodes

## Where it differs from the Java version

Compared on 84,000 random documents (most of them with mistakes put in, to compare the
line, column and wording as well), 666 awkward ones, and 6,867 real XML files. What each makes of XON
is the same. This is what differs in reading and writing XML:

- **Names.** Xerces goes by the letters that XML allowed in names until 2008. This goes by today's
  rules, as GRAMMAR.md does, and so reads a few more names. It also refuses a stray colon in a
  DOCTYPE's names, like `<!DOCTYPE a:>`, which Xerces lets through.
- **Old East Asian encodings.** Browsers map a few characters in Shift_JIS, EUC-JP, GB2312, Big5 and
  TIS-620 differently from Java. When writing any of them except TIS-620, characters beyond ASCII
  become references.
- **Encodings that only Java knows,** such as IBM855, are an error here.
- **Encoding names.** Xerces takes any text for one when it is given a string. This doesn't.

## An XSLT example

`samples/` has a small stylesheet, `reading-list.xsl.xon`, and a document for it, both written in
XON, with the same two in XML beside them. The JDK's own XSLT processor makes the same
`reading-list.html` from every pairing of the two formats. It reads XON through the Java project's
`XonReader`. After building as below, from this folder:

```
javac -cp "$CP" -d /tmp/vectors test/java/Transform.java
java -cp "$CP:/tmp/vectors" Transform samples/reading-list.xsl.xon samples/reading-list.xon
```

## Tests

`npm test` needs Node 20 or later. It checks 1,226 documents against what Java printed for them, takes
them round each loop five times, and tries the DOM if `jsdom` is installed.

For more, have the Java project print what it makes of random documents, or of your files:

```
cd ../java && mvn package && cd -
CP="../java/target/classes:../java/target/test-classes:../java/target/lib/*"
mkdir -p /tmp/vectors && javac -cp "$CP" -d /tmp/vectors test/java/Vectors.java
java -cp "$CP:/tmp/vectors" com.xiantrimble.xon.Vectors random 0 2500 > /tmp/random.jsonl
node test/match.js /tmp/random.jsonl
```

## The page

`page/` holds the live converter. `node page/build.js` puts the module and the samples into
`page.html` and writes `index.html`, which isn't in the repository.
